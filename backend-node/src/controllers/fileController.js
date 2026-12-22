'use strict';

import fs from 'fs';
import path from 'path';
import { randomUUID } from 'crypto';
import { pipeline } from 'stream';
import Busboy from 'busboy';
import utils from '../utils.js';
import { workingDir } from '../config.js';

// Keep the progress line shorter than the terminal so \r can overwrite it instead of wrapping.
const progressLabel = (name) => {
  const room = Math.max(8, (process.stdout.columns || 80) - 10);
  return name.length > room ? `…${name.slice(-(room - 1))}` : name;
};

const { INVALID_REQUEST } = utils;

// Full path for a path sent by a client, or null when it is malformed or ".." segments lead out of the shared folder.
const resolveShared = (...parts) => {
  if (parts.some((part) => part.includes('\0'))) {
    console.warn('Rejected a malformed path');
    return null;
  }
  const fullPath = path.join(workingDir, ...parts);
  const relative = path.relative(workingDir, fullPath);
  if (relative.split(path.sep)[0] !== '..' && !path.isAbsolute(relative)) return fullPath;
  console.warn(`Rejected a path outside the shared folder: ${fullPath}`);
  return null;
};

// Code unit order, the same as the Kotlin backend. localeCompare depends on the ICU data of the runtime.
const compareNames = (a, b) => {
  const [x, y] = [a.toLowerCase(), b.toLowerCase()];
  if (x === y) return 0;
  return x < y ? -1 : 1;
};

// tradeoff: caps the scan of a large tree without images; one buried past the limit counts as not found.
const MAX_COVER_DIRS = 2000;

// Path of the image nearest to the top of a folder tree, or null. Does not follow symlinked folders, which can loop.
const findCover = async (root, extensions) => {
  const queue = [root];
  for (let i = 0; i < queue.length && i < MAX_COVER_DIRS; i++) {
    const entries = await fs.promises.readdir(queue[i], { withFileTypes: true }).catch(() => []);
    const visible = entries
      .filter((entry) => !entry.name.startsWith('.'))
      .sort((a, b) => compareNames(a.name, b.name));
    const image = visible.find(
      (entry) => !entry.isDirectory() && extensions.includes(path.extname(entry.name).toLowerCase())
    );
    if (image) return utils.trimFromBeginning(path.join(queue[i], image.name), workingDir);
    queue.push(...visible.filter((entry) => entry.isDirectory()).map((entry) => path.join(queue[i], entry.name)));
  }
  return null;
};

const listHandler = (req, res) => {
  const dirname = req.body.dirname || ''; // '' is current directory
  const coverExtensions = (req.body.coverExtensions || '').split(',').filter(Boolean);
  const fullPath = resolveShared(dirname);
  if (!fullPath) return utils.jsonResponse(res, 'failed', INVALID_REQUEST);

  const fileInfos = [];
  if (utils.normalizePath(fullPath) != workingDir) {
    fileInfos.unshift({
      name: '..',
      path: utils.trimFromBeginning(path.dirname(fullPath), workingDir),
      type: 'directory',
      uploadTime: ''
    });
  }

  const data = { folder: utils.trimFromBeginning(fullPath, workingDir), files: fileInfos };
  fs.readdir(fullPath, async (err, files) => {
    if (err) return utils.jsonResponse(res, 'failed', 'Error listing files', data);

    const entries = await Promise.all(
      files
        .filter((file) => !file.startsWith('.'))
        .map(async (file) => {
          const filePath = path.join(fullPath, file);
          // Fails for a broken symlink, or a file removed since readdir.
          const stats = await fs.promises.stat(filePath).catch(() => null);
          if (!stats) return null;
          const isDirectory = stats.isDirectory();
          return {
            name: file,
            path: utils.trimFromBeginning(filePath, workingDir),
            type: isDirectory ? 'directory' : 'file',
            size: isDirectory ? undefined : stats.size,
            uploadTime: utils.formatDateTime(stats.mtime),
            cover: (isDirectory && coverExtensions.length && (await findCover(filePath, coverExtensions))) || undefined,
          };
        })
    );
    // 'directory' sorts before 'file'.
    fileInfos.push(
      ...entries.filter(Boolean).sort((a, b) => compareNames(a.type, b.type) || compareNames(a.name, b.name))
    );
    utils.jsonResponse(res, 'success', 'Files listed successfully', data);
  });
};

// Reason an upload may not be saved at filePath, or null.
const uploadRejection = (filePath, overwrite) => {
  if (!fs.existsSync(filePath)) return null;
  if (!fs.statSync(filePath).isFile()) return 'A folder with this name already exists';
  if (!overwrite) return 'File already exists. Set "overwrite": true in the metadata to replace it';
  try {
    // The final rename would replace a read-only file without complaint.
    fs.accessSync(filePath, fs.constants.W_OK);
    return null;
  } catch {
    return 'File is read-only';
  }
};

// Path of an empty file beside filePath. When filePath exists it gets the same permissions, before any content is
// written, so replacing a private file never exposes the new content.
const createTempFileFor = (filePath) => {
  const tempPath = path.join(path.dirname(filePath), `upload-${randomUUID()}.part`);
  fs.writeFileSync(tempPath, '');
  try {
    if (fs.existsSync(filePath)) {
      const { mode } = fs.statSync(filePath);
      // Skipped when equal, because file systems with fixed permissions can refuse any change.
      if (mode !== fs.statSync(tempPath).mode) fs.chmodSync(tempPath, mode & 0o777);
    }
  } catch (error) {
    fs.rmSync(tempPath, { force: true });
    throw error;
  }
  return tempPath;
};

const UPLOAD_INCOMPLETE = 'Upload ended before the file was complete';

// System errors contain server paths, so their own text goes only to the log.
const uploadError = (error) => {
  if (error.code === 'ENOSPC') return 'Not enough space';
  return error.syscall ? 'Failed to save the file' : UPLOAD_INCOMPLETE;
};

const uploadHandler = (req, res) => {
  const fail = (message) => {
    if (!res.headersSent) utils.jsonResponse(res, 'failed', message);
  };

  let metadata = {};
  try {
    metadata = utils.stringFields(JSON.parse(decodeURIComponent(req.headers['x-file-metadata'])));
  } catch (error) {
    console.error('X-File-Metadata is missing or invalid:', error.message);
  }
  const fileName = path.basename(metadata.filename ?? '');
  const filePath = resolveShared(metadata.dirname ?? '', fileName);
  const overwrite = metadata.overwrite === 'true';

  let busboy;
  try {
    busboy = Busboy({
      headers: req.headers,
      limits: {
        files: 1,
        fileSize: 8 * 1024 * 1024 * 1024, // 8GB limit
      },
    });
  } catch (error) {
    console.error(`Upload failed: ${error.message}`);
    req.resume();
    return fail(INVALID_REQUEST);
  }

  let uploadedBytes = 0;
  let lastReportedProgress = 0;
  let fileReceived = false;
  const fileSize = parseInt(req.headers['content-length'], 10);

  busboy.on('file', (fieldname, file, { mimeType }) => {
    fileReceived = true;
    const reject = (message) => {
      file.resume();
      fail(message);
    };
    if (!fileName.trim()) return reject('No filename provided in X-File-Metadata');
    if (!filePath) return reject(INVALID_REQUEST);
    let realPath = filePath;
    let tempPath;
    // An exception thrown in this callback would end the process.
    try {
      const rejection = uploadRejection(filePath, overwrite);
      if (rejection) return reject(rejection);
      // Renaming over a symlink would replace the link and leave the file it points to unchanged.
      if (fs.existsSync(filePath)) realPath = fs.realpathSync(filePath);
      fs.mkdirSync(path.dirname(realPath), { recursive: true });
      // Written beside the target and renamed when complete, so an interrupted upload leaves the old file intact.
      tempPath = createTempFileFor(realPath);
    } catch (error) {
      console.error(`Failed to handle file: ${error.message}`);
      return reject(uploadError(error));
    }

    console.log(`Upload started: ${filePath}`);

    file.on('data', (data) => {
      uploadedBytes += data.length;
      const currentProgress = Math.floor((uploadedBytes / fileSize) * 100);
      if (currentProgress === lastReportedProgress) return;
      lastReportedProgress = currentProgress;

      if (process.stdout.isTTY) process.stdout.write(`\r${progressLabel(fileName)}: ${currentProgress}%   `);
    });

    pipeline(file, fs.createWriteStream(tempPath), (err) => {
      let failure;
      try {
        if (err) throw err;
        failure = file.truncated ? 'File is too large' : uploadRejection(filePath, overwrite);
        if (!failure) fs.renameSync(tempPath, realPath);
      } catch (error) {
        console.error(`Failed to handle file: ${error.message}`);
        failure = uploadError(error);
      }
      if (failure) {
        fs.rmSync(tempPath, { force: true });
        return fail(failure);
      }

      // Always leave a final 100% line, since small files arrive in one chunk and never show an in-place update.
      process.stdout.write(`${process.stdout.isTTY ? '\r' : ''}${progressLabel(fileName)}: 100%   \n`);
      console.log('Upload completed:');
      console.group();
      console.log(
        '\x1b[36m%s\x1b[0m',
        `- File: ${filePath}
- Size: ${utils.formatFileSize(uploadedBytes)} (${uploadedBytes.toLocaleString()} bytes)
- MIME type: ${mimeType}`
      );
      console.groupEnd();

      utils.jsonResponse(res, 'success', 'File uploaded');
    });
  });

  // Unlike req.pipe(), pipeline also destroys busboy when the client disconnects, which ends the file stream above.
  pipeline(req, busboy, (err) => {
    if (!err && fileReceived) return;
    console.error(`Upload failed: ${err?.message ?? 'no file in the request'}`);
    fail(UPLOAD_INCOMPLETE);
  });
};

const getHandler = (req, res) => {
  const filename = req.params.filename;
  const rangeHeader = req.headers.range;
  console.log(`Get file: ${filename} ${rangeHeader ? `(${rangeHeader})` : ''}`);
  // sendFile throws on an empty path.
  res.sendFile(filename || '.', { root: workingDir }, (err) => {
    if (!err || res.headersSent) return;
    if (err.status === 416) return res.status(416).type('text').send('Range not satisfiable');
    res.status(404).type('text').send('File not found');
  });
};

const checkHandler = (req, res) => {
  const { dirname = '', filename = '' } = req.body;
  if (!filename.trim()) {
    return utils.jsonResponse(res, 'failed', 'No filename provided');
  }
  const filePath = resolveShared(dirname, filename);
  if (!filePath) return utils.jsonResponse(res, 'failed', INVALID_REQUEST);

  if (fs.existsSync(filePath)) {
    console.log(`Already exists: ${filePath}`);
    const isFile = fs.statSync(filePath).isFile();
    const message = isFile ? 'File already exists' : 'A folder with this name already exists';
    return utils.jsonResponse(res, 'failed', message, { canOverwrite: isFile });
  }

  return utils.jsonResponse(res, 'success', 'File can be uploaded');
};

export default {
  listHandler,
  uploadHandler,
  getHandler,
  checkHandler,
};
