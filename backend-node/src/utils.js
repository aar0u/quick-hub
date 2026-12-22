'use strict';

function formatFileSize(bytes) {
  if (typeof bytes !== 'number' || isNaN(bytes) || bytes < 0) {
    return '';
  }

  if (bytes === 0) return '0 B';

  const sizes = ['B', 'KB', 'MB', 'GB', 'TB'];
  const i = Math.floor(Math.log(bytes) / Math.log(1024));

  return parseFloat((bytes / Math.pow(1024, i)).toFixed(2)) + ' ' + sizes[i];
}

// Local time as "yyyy-MM-dd HH:mm:ss"
function formatDateTime(date) {
  const local = new Date(date.getTime() - date.getTimezoneOffset() * 60 * 1000);
  return local.toISOString().slice(0, 19).replace('T', ' ');
}

// Forward slashes only, none repeated or trailing. A trailing dot stays, because it can be part of a name.
function normalizePath(p) {
  const normalized = p.replace(/\\/g, '/').replace(/\/+/g, '/');
  return normalized === '/' ? normalized : normalized.replace(/\/$/, '');
}

function trimFromBeginning(str, tar) {
  // Normalize both paths to ensure consistent separators
  str = normalizePath(str);
  tar = normalizePath(tar);
  
  if (str.startsWith(tar)) {
    str = str.substring(tar.length);
  }
  // Remove leading slash or backslash for Windows compatibility
  while (str.startsWith('/') || str.startsWith('\\')) {
    str = str.substring(1);
  }
  return str;
}

// Request fields as strings, the way the Kotlin backend parses them: null counts as missing, and nested values throw.
function stringFields(fields) {
  const present = Object.entries(fields ?? {}).filter(([, value]) => value !== null);
  if (present.some(([, value]) => typeof value === 'object')) {
    throw Object.assign(new Error('Request fields must not be nested'), { status: 400 });
  }
  return Object.fromEntries(present.map(([key, value]) => [key, String(value)]));
}

function jsonResponse(res, status, message, data = null) {
  const response = { status, message };
  if (data) {
    response.data = data;
  }
  res.status(status === 'success' ? 200 : 400).json(response);
  return res;
}

// Vague on purpose, so a probing client does not learn which check it hit. The log has the reason.
const INVALID_REQUEST = 'Invalid request';

export default {
  INVALID_REQUEST,
  formatFileSize,
  formatDateTime,
  trimFromBeginning,
  stringFields,
  jsonResponse,
  normalizePath,
};
