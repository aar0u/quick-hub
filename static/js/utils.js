function formatDate(timestamp) {
  return new Date(timestamp).toLocaleString('en-SG', {
    dateStyle: 'short',
    timeStyle: 'short',
    hour12: false,
  });
}

function formatFileSize(bytes) {
  // Check if input is a valid number and greater than or equal to 0
  if (typeof bytes !== 'number' || isNaN(bytes) || bytes < 0) {
    return '';
  }

  if (bytes === 0) return '0 B';

  const sizes = ['B', 'KB', 'MB', 'GB', 'TB'];
  const i = Math.floor(Math.log(bytes) / Math.log(1024));

  return parseFloat((bytes / Math.pow(1024, i)).toFixed(2)) + ' ' + sizes[i];
}

function escapeFilename(filename) {
  return filename
    .replace(/%/g, '%25')
    .replace(/ /g, '%20')
    .replace(/#/g, '%23')
    .replace(/&/g, '%26')
    .replace(/\$/g, '%24')
    .replace(/\+/g, '%2B')
    .replace(/\?/g, '%3F')
    .replace(/\^/g, '%5E');
}

// fetch() rejects with a TypeError ("Failed to fetch") and XHR with 'Network error' when the server is unreachable.
function isUnreachable(error) {
  return error instanceof TypeError || error.message === 'Network error';
}

function errorMessage(error) {
  return isUnreachable(error) ? "Can't reach the server. Check the connection and try again." : error.message;
}

export { formatDate, formatFileSize, escapeFilename, errorMessage, isUnreachable };
