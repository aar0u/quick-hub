'use strict';
import utils from '../utils.js';

const history = [{ timestamp: Date.now(), text: 'Started' }];

const saveTextHandler = (req, res) => {
  const { text } = req.body;
  // Pad often carries passwords and codes, so the text itself stays out of the log.
  console.log(`Saved: ${text.length} chars`);

  if (history[history.length - 1].text !== text) history.push({ timestamp: Date.now(), text });
  return utils.jsonResponse(res, 'success', 'Saved successfully');
};

const getHistoryHandler = (req, res) => {
  return utils.jsonResponse(res, 'success', 'Load successfully', history);
};

export default {
  saveTextHandler,
  getHistoryHandler,
};
