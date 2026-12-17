import weightsUrl from './finetuned_best.bin?url';
import { predictRows } from './inference.js';

self.onmessage = async ({ data }) => {
  try {
    const response = await fetch(weightsUrl);
    if (!response.ok) throw new Error('Không tải được trọng số LSTM.');
    const weights = new Float32Array(await response.arrayBuffer());
    const rows = predictRows(data, weights, progress => self.postMessage({ progress }));
    self.postMessage({ rows });
  } catch (error) {
    self.postMessage({ error: error.message });
  }
};
