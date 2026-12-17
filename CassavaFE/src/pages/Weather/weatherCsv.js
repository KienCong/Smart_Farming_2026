import { features, lookback, sensorIds } from './lstm/inference.js';

export function readCsv(text, series) {
  const [header, ...lines] = text.trim().split(/\r?\n/);
  const delimiter = header.includes(';') ? ';' : ',';
  const split = line => line.trim().split(delimiter).map(cell => cell.trim().replace(/^"(.*)"$/, '$1'));
  const aliases = Object.fromEntries(features.map((name, i) => [name, sensorIds[i]]));
  aliases.Humidity = aliases.RH;
  const names = split(header).map(name => {
    if (name === 'Time') return 'timestamp';
    return series && Object.hasOwn(aliases, name) ? aliases[name] + '_' + series : name;
  });
  const required = ['timestamp', ...sensorIds.flatMap(id => series
    ? [id + '_' + series] : [id + '_actual', id + '_predict'])];
  const missing = required.filter(name => !names.includes(name));
  if (missing.length) throw new Error('Thiếu cột: ' + missing.join(', '));
  const rows = [];
  lines.forEach((line, i) => {
    if (!line.trim()) return;
    const values = split(line);
    const row = Object.fromEntries(names.map((name, j) => [name, values[j]]));
    if (!row.timestamp || values.length !== names.length) throw new Error('Dòng CSV không hợp lệ: ' + (i + 2));
    const clock = /^(?:[01]\d|2[0-3]):[0-5]\d(?::[0-5]\d)?$/.test(row.timestamp);
    if (clock) {
      const [hours, minutes, seconds = 0] = row.timestamp.split(':').map(Number);
      row.time = new Date().setHours(hours, minutes, seconds, 0);
    } else {
      const dateOnly = /^\d{4}-\d{2}-\d{2}$/.test(row.timestamp);
      row.time = Date.parse(dateOnly ? row.timestamp + 'T00:00:00' : row.timestamp.replace(/^(\d{4}-\d{2}-\d{2}) /, '$1T'));
    }
    if (!Number.isFinite(row.time)) throw new Error('Thời gian không hợp lệ ở dòng ' + (i + 2));
    for (const key of required.slice(1)) {
      if (!row[key] || !Number.isFinite(Number(row[key]))) {
        throw new Error('Giá trị không hợp lệ ở dòng ' + (i + 2) + ', cột ' + key);
      }
      row[key] = Number(row[key]);
    }
    rows.push(Object.fromEntries([...required, 'time'].map(key => [key, row[key]])));
  });
  if (!rows.length) throw new Error('Tệp CSV chưa có dữ liệu.');
  return rows;
}

export function readLstmCsv(text) {
  const rows = readCsv(text, 'actual');
  if (rows.length <= lookback) {
    throw new Error(`LSTM cần ít nhất ${lookback + 1} dòng dữ liệu theo giờ. Tệp có ${rows.length} dòng.`);
  }
  rows.sort((a, b) => a.time - b.time);
  for (let i = 1; i < rows.length; i++) {
    if (rows[i].time - rows[i - 1].time !== 3600000) {
      throw new Error('LSTM cần các mốc cách nhau đúng 1 giờ. Kiểm tra ' + rows[i].timestamp + '.');
    }
  }
  return rows;
}
