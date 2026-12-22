// With coverExtensions (comma-separated), each folder that contains such a file gets its path as `cover`.
export async function fetchList(dirname, coverExtensions) {
  const response = await fetch('/file/list', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
    },
    body: JSON.stringify({ dirname, coverExtensions }),
  });
  return response.json();
}

export async function checkFile(dirname, filename) {
  const response = await fetch('/file/check', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
    },
    body: JSON.stringify({ dirname, filename }),
  });
  return response.json();
}

// The server refuses to replace an existing file unless overwrite is true.
export async function addFile(dirname, file, onProgress, overwrite = false) {
  const formData = new FormData();
  const metadata = JSON.stringify({
    dirname,
    filename: file.name,
    overwrite,
  });

  formData.append('files', file);

  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open('POST', '/file/add', true);
    
    // Add metadata to header
    xhr.setRequestHeader('X-File-Metadata', encodeURIComponent(metadata));

    xhr.upload.onprogress = (e) => {
      if (e.lengthComputable && onProgress) {
        const percentComplete = (e.loaded / e.total) * 100;
        onProgress(percentComplete);
      }
    };

    xhr.onload = () => {
      try {
        const response = JSON.parse(xhr.responseText);
        resolve(response);
      } catch (error) {
        reject(new Error('Invalid response'));
      }
    };

    xhr.onerror = () => {
      reject(new Error('Network error'));
    };

    xhr.send(formData);
  });
}
