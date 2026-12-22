import { escapeFilename } from './utils.js';
import { fetchList } from './api/fileApi.js';
import { registerShortcuts } from './shortcuts.js';
import { openLightbox, closeLightbox, isLightboxOpen } from './lightbox.js';

let dirname = '';

const ALLOWED_EXTENSIONS = ['.png', '.jpg', '.jpeg', '.gif', '.webp', '.bmp', '.svg'];

const gallery = document.getElementById('gallery');

function isImage(file) {
    const ext = '.' + file.name.split('.').pop().toLowerCase();
    return file.type === 'file' && ALLOWED_EXTENSIONS.includes(ext);
}

function imageUrl(path) {
    return `/file/${escapeFilename(path)}`;
}

function openFolder(path) {
    dirname = path;
    loadImages();
}

// Load the images of the current directory and its folders that contain images
async function loadImages() {
    const requested = dirname;
    try {
        const result = await fetchList(requested, ALLOWED_EXTENSIONS.join(','));
        // Another folder was opened while this one was loading.
        if (requested !== dirname) return;

        const files = result.data?.files ?? [];
        const parent = files.find(file => file.name === '..');
        const folders = files.filter(file => file.cover);
        const images = files.filter(isImage);

        displayGallery(parent, result.data?.folder ?? '', folders, images);
    } catch (error) {
        console.error(error);
        gallery.innerHTML = '<p class="no-images">Failed to load images</p>';
    }
}

function createBackButton(parent, currentFolder) {
    const button = document.createElement('button');
    button.className = 'folder-back';
    button.textContent = `← ${currentFolder}`;
    button.title = 'Back to parent folder';
    button.addEventListener('click', () => openFolder(parent.path));
    return button;
}

function createFolderTile(folder) {
    const tile = document.createElement('button');
    tile.className = 'thumbnail-container folder-tile';
    tile.title = folder.name;

    const name = document.createElement('span');
    name.className = 'folder-name';
    name.textContent = folder.name;

    tile.append(...createThumbnail(folder.cover, ''), name);
    tile.addEventListener('click', () => openFolder(folder.path));
    return tile;
}

// Returns the lazily loaded image and the placeholder that covers it until then
function createThumbnail(path, alt) {
    const img = document.createElement('img');
    img.alt = alt;
    img.className = 'thumbnail';
    img.loading = 'lazy';
    img.src = imageUrl(path);

    const loading = document.createElement('div');
    loading.className = 'loading-placeholder';
    loading.innerHTML = '<span>Loading</span>';

    img.addEventListener('load', () => {
        loading.style.display = 'none';
    });
    img.addEventListener('error', () => {
        loading.innerHTML = '<span>Failed</span>';
    });

    return [img, loading];
}

// Display folders, then the thumbnails
function displayGallery(parent, currentFolder, folders, images) {
    gallery.innerHTML = '';

    // Use DocumentFragment for better performance
    const fragment = document.createDocumentFragment();

    if (parent) fragment.appendChild(createBackButton(parent, currentFolder));
    folders.forEach(folder => fragment.appendChild(createFolderTile(folder)));

    if (images.length === 0 && folders.length === 0) {
        const empty = document.createElement('p');
        empty.className = 'no-images';
        empty.textContent = 'No images';
        fragment.appendChild(empty);
    }

    const urls = images.map(image => imageUrl(image.path));
    images.forEach((image, index) => {
        const container = document.createElement('div');
        container.className = 'thumbnail-container';
        const [img, loading] = createThumbnail(image.path, image.name);
        img.addEventListener('click', () => openLightbox(urls, index));
        container.append(img, loading);
        fragment.appendChild(container);
    });
    
    gallery.appendChild(fragment);
}

registerShortcuts({
    r: () => {
        if (!isLightboxOpen()) loadImages();
    },
    backspace: () => {
        if (isLightboxOpen()) closeLightbox();
        else gallery.querySelector('.folder-back')?.click();
    },
});

// Initialize gallery on page load
loadImages();
