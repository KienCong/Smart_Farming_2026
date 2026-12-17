import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { readCsv, readLstmCsv } from '../src/pages/Weather/weatherCsv.js';
import { predictRows, sensorIds } from '../src/pages/Weather/lstm/inference.js';

const header = 'timestamp,Temperature,RH,Rain,Radiation,Wind';
const lines = Array.from({ length: 50 }, (_, i) => {
  const time = new Date(Date.UTC(2023, 10, 1, i)).toISOString().slice(0, 19).replace('T', ' ');
  return time + (i === 48 ? ',45,85,10,0.2,1.2' : ',23.1,85,0,0.2,1.2');
});
const csv = rows => [header, ...rows].join('\n');

test('KB3 hourly data is ordered and checked before prediction', () => {
  assert.equal(readLstmCsv(csv(lines.toReversed()))[0].timestamp, '2023-11-01 00:00:00');
  assert.throws(() => readLstmCsv(csv(lines.slice(0, 48))), /ít nhất 49/);
  assert.throws(() => readLstmCsv(csv(lines.filter((_, i) => i !== 17))), /1 giờ/);
  assert.throws(() => readLstmCsv(csv([...lines, lines[0]])), /1 giờ/);
  assert.throws(() => readLstmCsv(csv(lines).replace(',85,', ',,')), /không hợp lệ/);
  assert.throws(() => readLstmCsv(csv(lines).replace('Wind', 'Missing')), /Thiếu cột/);
});

test('Keras predictions, per-feature flags and corrected history match the original .h5', () => {
  const buffer = readFileSync(new URL('../src/pages/Weather/lstm/finetuned_best.bin', import.meta.url));
  const weights = new Float32Array(buffer.buffer, buffer.byteOffset, buffer.byteLength / 4);
  const rows = predictRows(readLstmCsv(csv(lines)), weights);
  assert.ok(rows.slice(0, 48).every(row => row.temperature_predict === undefined && row.rain_anomaly === undefined));
  assert.equal(rows[48].temperature_actual, 45);
  assert.equal(rows[48].rain_actual, 10);
  assert.deepEqual(sensorIds.map(id => rows[48][id + '_anomaly']), [true, false, true, false, false]);
  assert.ok(sensorIds.every(id => rows[49][id + '_anomaly'] === false));

  // Keras 3, LSTM(64, return_sequences=True) -> LSTM(32) -> Dense(5).
  const expected = [
    [24.548866, 86.122818, 0.032455, 0.214750, 1.461081],
    [25.597176, 84.934311, 0.028349, 0.263004, 1.453936],
  ];
  expected.forEach((vector, i) => sensorIds.forEach((id, j) => {
    assert.ok(Math.abs(rows[i + 48][id + '_predict'] - vector[j]) < 1e-4, id);
  }));
});

test('separate predictions and combined CSV files remain readable', () => {
  const names = sensorIds.flatMap(id => [id + '_actual', id + '_predict']);
  const text = ['timestamp,' + names.join(','), '09:00,' + names.map((_, i) => i).join(',')].join('\n');
  assert.equal(readCsv(text)[0].wind_predict, 9);
  assert.equal(readCsv(text, 'predict')[0].relativeHumidity_predict, 3);
  assert.equal(readCsv(csv(lines), 'actual')[0].temperature_actual, 23.1);
});
