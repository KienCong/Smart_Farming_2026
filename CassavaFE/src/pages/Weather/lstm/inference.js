import config from './scaler_and_config.json' with { type: 'json' };
import calibration from './best_k.json' with { type: 'json' };

export const { lookback, features } = config;
export const sensorIds = ['temperature', 'relativeHumidity', 'rain', 'radiation', 'wind'];
export const thresholds = features.map((name, i) => calibration.k_by_feature[name] * calibration.sigma[i]);
const size = features.length;

function addProduct(output, input, kernel) {
  for (let i = 0, k = 0; i < input.length; i++) {
    const value = input[i];
    for (let j = 0; j < output.length; j++) output[j] += value * kernel[k++];
  }
}

const sigmoid = x => 1 / (1 + Math.exp(-x));

function lstmLayer(take, inputs, units) {
  const width = 4 * units;
  const kernel = take(inputs * width);
  const recurrent = take(units * width);
  const bias = take(width);
  const gates = new Float32Array(width);
  const cell = new Float32Array(units);
  const hidden = new Float32Array(units);

  return {
    reset() {
      cell.fill(0);
      hidden.fill(0);
    },
    step(input) {
      gates.set(bias);
      addProduct(gates, input, kernel);
      addProduct(gates, hidden, recurrent);
      // Keras packs the input, forget, candidate and output gates in this order.
      for (let i = 0; i < units; i++) {
        cell[i] = sigmoid(gates[units + i]) * cell[i] + sigmoid(gates[i]) * Math.tanh(gates[2 * units + i]);
        hidden[i] = sigmoid(gates[3 * units + i]) * Math.tanh(cell[i]);
      }
      return hidden;
    },
  };
}

function createForecast(weights) {
  let offset = 0;
  function take(count) {
    const values = weights.subarray(offset, offset + count);
    offset += count;
    return values;
  }
  const [a, b] = config.units;
  const first = lstmLayer(take, size, a);
  const second = lstmLayer(take, a, b);
  const kernel = take(b * size);
  const bias = take(size);
  if (offset !== weights.length) throw new Error('Trọng số không khớp cấu hình LSTM.');

  return history => {
    first.reset();
    second.reset();
    let hidden;
    for (const input of history) hidden = second.step(first.step(input));
    const prediction = bias.slice();
    addProduct(prediction, hidden, kernel);
    for (let i = 0; i < size; i++) {
      prediction[i] = prediction[i] * config.std_nasa[i] + config.mean_nasa[i];
      if (!Number.isFinite(prediction[i])) throw new Error('Dự đoán LSTM không hợp lệ.');
      if (features[i] === 'RH') prediction[i] = Math.min(100, Math.max(0, prediction[i]));
      if (['Rain', 'Radiation', 'Wind'].includes(features[i])) prediction[i] = Math.max(0, prediction[i]);
    }
    return prediction;
  };
}

export function predictRows(rows, weights, onProgress) {
  const forecast = createForecast(weights);
  const history = [];
  return rows.map((row, index) => {
    const prediction = history.length === lookback ? forecast(history) : null;
    const result = { ...row };
    const next = new Float32Array(size);
    sensorIds.forEach((name, i) => {
      const actual = row[name + '_actual'];
      let value = actual;
      if (prediction) {
        const anomaly = Math.abs(actual - prediction[i]) > thresholds[i];
        result[name + '_predict'] = prediction[i];
        result[name + '_anomaly'] = anomaly;
        // Preserve the observation for display, but keep outliers out of subsequent windows.
        if (anomaly) value = prediction[i];
      }
      next[i] = (value - config.mean_nasa[i]) / config.std_nasa[i];
    });
    if (prediction) history.shift();
    history.push(next);
    if (index % 48 === 0) onProgress?.(Math.round(100 * index / rows.length));
    return result;
  });
}
