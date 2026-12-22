'use strict';

import express from 'express';
import path from 'path';
import fs from 'fs';
import { fileURLToPath } from 'url';
import { workingDir } from './config.js';
import utils from './utils.js';
import { router as textRoutes } from './routes/textRoutes.js';
import { router as fileRoutes } from './routes/fileRoutes.js';

const app = express();
const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

// Ensure the upload directory exists
if (!fs.existsSync(workingDir)) {
  fs.mkdirSync(workingDir, { recursive: true });
}

// Middleware
app.use(express.urlencoded({ extended: true, limit: '4mb' }));
app.use(express.json({ limit: '4mb' }));
app.use((req, res, next) => {
  req.body = utils.stringFields(req.body);
  next();
});
app.use(express.static(path.join(__dirname, '../../static')));

// Routes
app.use('/text', textRoutes);
app.use('/file', fileRoutes);

// Default route
app.get('/', (req, res) => {
  res.sendFile(path.join(__dirname, '../../static', 'pad.html'));
});

app.use((req, res) => {
  res.status(404).type('text').send('404 Not Found');
});

// Without this, Express answers with a stack trace. It recognizes an error handler by its four parameters.
app.use((err, req, res, next) => {
  console.error('Error handling request:', err);
  if (res.headersSent) return next(err);
  const isClientError = err.status >= 400 && err.status < 500;
  res
    .status(isClientError ? 400 : 500)
    .json({ status: 'failed', message: isClientError ? utils.INVALID_REQUEST : 'Internal server error' });
});

export { app };
