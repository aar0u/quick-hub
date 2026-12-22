import { formatDate, errorMessage } from './utils.js';
import { fetchList, addText } from './api/textApi.js';
import { addFile, checkFile } from './api/fileApi.js';
import { showToast, closeToastByKey, showInfo, showError, showSuccess } from './toast.js';
import { registerShortcuts } from './shortcuts.js';
import { openLightbox, closeLightbox } from './lightbox.js';

const textArea = document.getElementById('text-area');
const historyList = document.getElementById('history-list');

// A pasted image is stored as a file in this folder; its history entry is just the file's URL path.
const IMAGE_DIR = 'pad';
const IMAGE_EXTENSIONS = {
  'image/png': 'png',
  'image/jpeg': 'jpg',
  'image/gif': 'gif',
  'image/webp': 'webp',
};
const IMAGE_ENTRY = /^\/file\/pad\/[\w-]+\.(png|jpg|gif|webp)$/;
const IMAGE_PROGRESS_TOAST_KEY = 'image-progress';

async function updateList() {
  try {
    const data = await fetchList();
    historyList.innerHTML = '';
    // Newest first, like the list
    const imageUrls = data.map((item) => item.text).filter((text) => IMAGE_ENTRY.test(text)).reverse();
    data.forEach((item) => {
      const listItem = document.createElement('li');
      if (IMAGE_ENTRY.test(item.text)) {
        listItem.append(`${formatDate(item.timestamp)}: `, createImageLink(item.text));
        listItem.addEventListener('click', (event) => {
          // Ctrl/Cmd+click on the link still opens the file in a new tab.
          if (event.ctrlKey || event.metaKey) return;
          event.preventDefault();
          openLightbox(imageUrls, imageUrls.indexOf(item.text));
        });
      } else {
        listItem.textContent = `${formatDate(item.timestamp)}: ${item.text}`;
        listItem.addEventListener('click', () => handleCopy(item.text));
      }
      historyList.prepend(listItem);
    });
  } catch (error) {
    console.error(error);
  }
}

function createImageLink(url) {
  const link = document.createElement('a');
  link.className = 'pad-image';
  link.href = url;
  const image = document.createElement('img');
  image.src = url;
  image.alt = 'Pasted image';
  image.loading = 'lazy';
  link.appendChild(image);
  return link;
}

// One paste at a time, so a quick second paste of the same image sees the result of the first.
let pasteQueue = Promise.resolve();

function handlePaste(event) {
  // Office apps put a rendered picture next to the text they copy; the text is what is wanted there.
  if (event.clipboardData.types.includes('text/plain')) return;

  const images = Array.from(event.clipboardData.files).filter((file) => file.type.startsWith('image/'));
  if (!images.length) return;
  event.preventDefault();
  pasteQueue = pasteQueue.then(() => saveImages(images));
}

async function saveImages(images) {
  for (const image of images) {
    if (!(await saveImage(image))) break;
  }
  closeToastByKey(IMAGE_PROGRESS_TOAST_KEY);
  await updateList();
}

// 53-bit non-cryptographic hash (cyrb53). crypto.subtle is missing here, because plain HTTP on a LAN
// is not a secure context.
async function hashContent(blob) {
  let h1 = 0xdeadbeef;
  let h2 = 0x41c6ce57;
  for (const byte of new Uint8Array(await blob.arrayBuffer())) {
    h1 = Math.imul(h1 ^ byte, 2654435761);
    h2 = Math.imul(h2 ^ byte, 1597334677);
  }
  h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507) ^ Math.imul(h2 ^ (h2 >>> 13), 3266489909);
  h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507) ^ Math.imul(h1 ^ (h1 >>> 13), 3266489909);
  return (4294967296 * (2097151 & h2) + (h1 >>> 0)).toString(36);
}

async function saveImage(image) {
  const extension = IMAGE_EXTENSIONS[image.type];
  if (!extension) {
    showError(`Unsupported image type: ${image.type}`);
    return false;
  }

  try {
    // Named by content, so pasting the same image again finds the stored file instead of adding a copy.
    const name = `${await hashContent(image)}-${image.size}.${extension}`;
    const url = `/file/${IMAGE_DIR}/${name}`;

    const check = await checkFile(IMAGE_DIR, name);
    const isStored = Boolean(check.data?.canOverwrite);
    if (!isStored) {
      const file = new File([image], name, { type: image.type });
      const upload = await addFile(IMAGE_DIR, file, (percent) => {
        showToast(`Uploading image ${percent.toFixed(0)}%`, { key: IMAGE_PROGRESS_TOAST_KEY });
      });
      if (upload.status !== 'success') throw new Error(upload.message);
    }

    // The history is lost when the server restarts, so a stored image may still need its entry.
    const history = await fetchList();
    if (history.some((item) => item.text === url)) {
      showInfo('Image is already in the list');
      return true;
    }

    const result = await addText(url);
    if (result.status !== 'success') throw new Error(result.message);
    showSuccess('Image saved');
    return true;
  } catch (error) {
    console.error(error);
    showError(errorMessage(error));
    return false;
  }
}

async function handleSave() {
  try {
    const result = await addText(textArea.value);
    if (result.status === 'success') {
      showSuccess(result.message);
      await updateList();
    } else {
      showError(result.message);
    }
  } catch (error) {
    console.error(error);
    showError(errorMessage(error));
  }
}

function handleCopy(text) {
  textArea.value = text;
  textArea.select();
  document.execCommand('copy');
  showInfo('Copied');
}

document.getElementById('saveButton').addEventListener('click', handleSave);
document.getElementById('refreshButton').addEventListener('click', updateList);
registerShortcuts({ r: updateList, backspace: closeLightbox });
document.addEventListener('paste', handlePaste);
document.addEventListener('keydown', (event) => {
  if (event.ctrlKey && event.key === 'Enter') handleSave();
});
document.addEventListener('DOMContentLoaded', updateList);
