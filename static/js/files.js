import { formatFileSize, escapeFilename, errorMessage, isUnreachable } from './utils.js';
import { checkFile, addFile, fetchList } from './api/fileApi.js';
import { showToast, closeToastByKey, showError, showSuccess } from './toast.js';

const elements = {
  fileInput: document.getElementById('fileInput'),
  folder: document.getElementById('folder'),
  fileList: document
    .getElementById('fileList')
    .getElementsByTagName('tbody')[0],
};

let dirname = '';
const UPLOAD_PROGRESS_TOAST_KEY = 'upload-progress';

async function updateList() {
  try {
    const result = await fetchList(dirname);

    if (result.status !== 'success') {
      showError(result.message);
    }

    // The folder shows in the header cell that is always there, so entering a folder moves nothing.
    // Only the current folder is shown (…/ marks parents); the full path stays in the tooltip.
    const levels = (result.data.folder || '').split('/').filter(Boolean);
    elements.folder.textContent = levels.length
      ? (levels.length > 1 ? '…/' : '/') + levels[levels.length - 1]
      : 'Name';
    elements.folder.title = levels.join('/');
    elements.fileList.innerHTML = '';

    result.data.files.forEach((file) => {
      elements.fileList.appendChild(createFileRow(file));
    });
  } catch (error) {
    console.error(error);
    showError(errorMessage(error));
  }
}

async function handleUpload() {
  const files = Array.from(elements.fileInput.files);
  if (!files.length) return;

  // One request per file: the server stores a single file per request. Overall
  // progress is bytes sent so far over the total bytes of the accepted files.
  const accepted = [];
  for (const file of files) {
    try {
      const checkResult = await checkFile(dirname, file.name);
      if (checkResult.status === 'success') accepted.push(file);
      else showError(`${file.name}: ${checkResult.message}`);
    } catch (error) {
      // An unreachable server fails every file the same way, so report it once and stop.
      if (isUnreachable(error)) return showError(errorMessage(error));
      showError(`${file.name}: ${errorMessage(error)}`);
    }
  }

  const totalBytes = accepted.reduce((sum, f) => sum + f.size, 0);
  let doneBytes = 0;
  let uploaded = 0;
  for (const [index, file] of accepted.entries()) {
    try {
      const res = await addFile(dirname, file, (progress) => {
        const sent = doneBytes + (file.size * progress) / 100;
        const percent = totalBytes ? (sent / totalBytes) * 100 : progress;
        showToast(`Uploading ${index + 1}/${accepted.length} ${percent.toFixed(0)}%`, {
          type: 'info',
          key: UPLOAD_PROGRESS_TOAST_KEY,
        });
      });
      uploaded++;
      if (accepted.length === 1) showSuccess(res.message);
    } catch (error) {
      if (isUnreachable(error)) {
        closeToastByKey(UPLOAD_PROGRESS_TOAST_KEY);
        return showError(errorMessage(error));
      }
      showError(`${file.name}: ${errorMessage(error)}`);
    }
    doneBytes += file.size;
  }

  closeToastByKey(UPLOAD_PROGRESS_TOAST_KEY);
  if (accepted.length > 1 && uploaded) showSuccess(`Uploaded ${uploaded}/${accepted.length} files`);
  if (uploaded) {
    elements.fileInput.value = '';
    await updateList();
  }
}

function createFileRow(file) {
  const tr = document.createElement('tr');
  const fileName = escapeFilename(file.path);
  const href =
    file.type === 'directory' ? `#` : `/file/${fileName}`;

  const td = document.createElement('td');
  const a = document.createElement('a');
  a.href = href;
  a.className = file.name === '..' ? 'parent-dir' : '';
  a.textContent = file.name;
  a.addEventListener('click', (event) => {
    event.preventDefault();
  });

  td.appendChild(a);
  tr.appendChild(td);
  tr.appendChild(document.createElement('td')).textContent = formatFileSize(file.size) || '-';
  tr.appendChild(document.createElement('td')).textContent = file.uploadTime || '-';

  (async () => {
    try { (await import('./fileActions.js')).pushButton(td, file); }
    catch (e) { /* Ignore error */ }
  })();

  if (file.type === 'directory') {
    tr.addEventListener('click', (e) => {
      e.preventDefault();
      dirname = file.path;
      updateList();
    });
  } else {
    tr.addEventListener('click', () => {
      window.location.href = href;
    });
  }

  return tr;
}

document.getElementById('uploadButton').addEventListener('click', handleUpload);
document.getElementById('refreshButton').addEventListener('click', updateList);
document.addEventListener('DOMContentLoaded', updateList);
