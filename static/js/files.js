import { formatFileSize, escapeFilename, errorMessage, isUnreachable } from './utils.js';
import { checkFile, addFile, fetchList } from './api/fileApi.js';
import { showToast, closeToastByKey, showError, showSuccess } from './toast.js';
import { registerShortcuts } from './shortcuts.js';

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
  if (await uploadFiles(Array.from(elements.fileInput.files))) elements.fileInput.value = '';
}

function isFileDrag(event) {
  return event.dataTransfer.types.includes('Files');
}

function handleDragOver(event) {
  if (!isFileDrag(event)) return;
  event.preventDefault();
  event.dataTransfer.dropEffect = 'copy';
  document.body.classList.add('drag-over');
}

function handleDragLeave(event) {
  // relatedTarget is null only when the drag leaves the window, not when it crosses elements.
  if (!event.relatedTarget) document.body.classList.remove('drag-over');
}

async function handleDrop(event) {
  if (!isFileDrag(event)) return;
  event.preventDefault();
  document.body.classList.remove('drag-over');

  const files = [];
  for (const item of event.dataTransfer.items) {
    if (item.kind !== 'file') continue;
    const file = item.getAsFile();
    // A folder arrives as a File that cannot be read, which would look like a network error.
    if (item.webkitGetAsEntry()?.isDirectory) showError(`${file.name}: Folders are not supported`);
    else files.push(file);
  }
  await uploadFiles(files);
}

function confirmOverwrite(files, hasOthers) {
  const names = files.map((file) => file.name);
  if (names.length === 1 && !hasOthers) return confirm(`${names[0]} already exists. Overwrite it?`);

  const shown = names.slice(0, 10);
  if (names.length > shown.length) shown.push(`…and ${names.length - shown.length} more`);
  const cancelHint = hasOthers ? 'Cancel skips them and uploads the rest.' : 'Cancel uploads nothing.';
  return confirm(`Already exists:\n${shown.join('\n')}\n\nOverwrite? ${cancelHint}`);
}

// Resolves to true when at least one file was uploaded.
async function uploadFiles(files) {
  if (!files.length) return false;

  // One request per file: the server stores a single file per request. Overall
  // progress is bytes sent so far over the total bytes of the accepted files.
  const accepted = [];
  const existing = [];
  for (const file of files) {
    try {
      const checkResult = await checkFile(dirname, file.name);
      if (checkResult.status === 'success') accepted.push(file);
      else if (checkResult.data?.canOverwrite) existing.push(file);
      else showError(`${file.name}: ${checkResult.message}`);
    } catch (error) {
      // An unreachable server fails every file the same way, so report it once and stop.
      if (isUnreachable(error)) {
        showError(errorMessage(error));
        return false;
      }
      showError(`${file.name}: ${errorMessage(error)}`);
    }
  }

  if (existing.length && confirmOverwrite(existing, accepted.length > 0)) accepted.push(...existing);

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
      }, existing.includes(file));
      if (res.status !== 'success') throw new Error(res.message);
      uploaded++;
      if (accepted.length === 1) showSuccess(res.message);
    } catch (error) {
      if (isUnreachable(error)) {
        closeToastByKey(UPLOAD_PROGRESS_TOAST_KEY);
        showError(errorMessage(error));
        return false;
      }
      showError(`${file.name}: ${errorMessage(error)}`);
    }
    doneBytes += file.size;
  }

  closeToastByKey(UPLOAD_PROGRESS_TOAST_KEY);
  if (accepted.length > 1 && uploaded) showSuccess(`Uploaded ${uploaded}/${accepted.length} files`);
  if (uploaded) await updateList();
  return uploaded > 0;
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
registerShortcuts({
  r: updateList,
  backspace: () => elements.fileList.querySelector('.parent-dir')?.click(),
});
document.addEventListener('dragover', handleDragOver);
document.addEventListener('dragleave', handleDragLeave);
document.addEventListener('drop', handleDrop);
document.addEventListener('DOMContentLoaded', updateList);
