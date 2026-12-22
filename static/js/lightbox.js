// Full-size image viewer over the current page. Pages that use it also link css/lightbox.css.
const modal = document.createElement('div');
modal.className = 'modal';
modal.innerHTML = `
  <span class="close">&times;</span>
  <button class="nav-button prev" aria-label="Previous image">&#10094;</button>
  <img class="modal-content" alt="">
  <button class="nav-button next" aria-label="Next image">&#10095;</button>
`;
document.body.appendChild(modal);

const image = modal.querySelector('.modal-content');
const navButtons = modal.querySelectorAll('.nav-button');
let urls = [];
let currentIndex = 0;

// Wraps around at either end
function showImage(index) {
  currentIndex = (index + urls.length) % urls.length;
  image.src = urls[currentIndex];
}

export function openLightbox(imageUrls, index) {
  urls = imageUrls;
  navButtons.forEach((button) => {
    button.hidden = urls.length < 2;
  });
  modal.style.display = 'flex';
  showImage(index);
  document.body.style.overflow = 'hidden';
}

export function closeLightbox() {
  modal.style.display = 'none';
  document.body.style.overflow = 'auto';
}

export function isLightboxOpen() {
  return modal.style.display === 'flex';
}

modal.querySelector('.close').addEventListener('click', closeLightbox);
modal.querySelector('.prev').addEventListener('click', () => showImage(currentIndex - 1));
modal.querySelector('.next').addEventListener('click', () => showImage(currentIndex + 1));
modal.addEventListener('click', (event) => {
  if (event.target === modal) closeLightbox();
});

document.addEventListener('keydown', (event) => {
  if (!isLightboxOpen()) return;
  if (event.key === 'Escape') closeLightbox();
  else if (event.key === 'ArrowLeft') showImage(currentIndex - 1);
  else if (event.key === 'ArrowRight') showImage(currentIndex + 1);
});
