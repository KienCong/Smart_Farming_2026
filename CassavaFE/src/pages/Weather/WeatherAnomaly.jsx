import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, DatePicker, Dropdown, Empty, Space, Tag, Typography } from 'antd';
import dayjs from 'dayjs';
import { Link } from 'react-router-dom';
import {
  ArrowLeftOutlined,
  DeleteOutlined,
  DownloadOutlined,
  DownOutlined,
  UploadOutlined,
} from '@ant-design/icons';
import {
  CartesianGrid,
  Legend,
  Line,
  LineChart,
  ReferenceDot,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { readCsv, readLstmCsv } from './weatherCsv.js';
import { features, lookback, sensorIds } from './lstm/inference.js';
import AnomalySummary from './lstm/AnomalySummary.jsx';
import './WeatherAnomaly.css';

const sensors = [
  ['temperature', 'Nhiệt độ môi trường', '°C', 28, 4],
  ['relativeHumidity', 'Độ ẩm không khí', '%', 75, 9],
  ['rain', 'Lượng mưa tích lũy', 'mm', 0, 1],
  ['radiation', 'Bức xạ mặt trời', 'MJ/m²/h', 0, 2],
  ['wind', 'Tốc độ gió', 'm/s', 2, 0.8],
];

function demoRows() {
  return Array.from({ length: 24 }, (_, hour) => {
    const row = { timestamp: String(hour).padStart(2, '0') + ':00', time: new Date().setHours(hour, 0, 0, 0) };
    sensors.forEach(([id, , , base, amplitude], index) => {
      const signal = Math.sin(((hour - 6) * Math.PI) / 12);
      const actual =
        id === 'rain'
          ? Math.max(0, hour - 14) * 0.4
          : base + amplitude * (id === 'relativeHumidity' ? -signal : signal);
      row[id + '_actual'] = +Math.max(0, actual).toFixed(2);
      row[id + '_predict'] = +Math.max(0, actual + amplitude * 0.2 * Math.cos(hour + index + 1)).toFixed(2);
    });
    return row;
  });
}

export default function WeatherAnomaly({ separateFiles = false }) {
  const [model, setModel] = useState('LSTM');
  const [files, setFiles] = useState({});
  const [results, setResults] = useState({});
  const [importing, setImporting] = useState(false);
  const [progress, setProgress] = useState(null);
  const busy = importing || progress !== null;
  const worker = useRef(null);
  const [error, setError] = useState('');
  const input = useRef(null);
  const importSeries = useRef(null);
  const file = files[model];
  const [dateRange, setDateRange] = useState(null);
  useEffect(() => () => worker.current?.terminate(), []);

  const isLstm = !separateFiles && model === 'LSTM';
  const source = results[model] ?? (separateFiles || isLstm ? [] : demoRows());
  const firstTime = source[0]?.time ?? file?.rows[0]?.time;
  const latest = source.reduce((max, row) => Math.max(max, row.time), -Infinity);
  const defaultStart = separateFiles || isLstm ? -Infinity : latest - 86400000;
  const start = dateRange ? dateRange[0].startOf('day').valueOf() : defaultStart;
  const end = dateRange ? dateRange[1].endOf('day').valueOf() : latest;
  const rows = source.filter((row) => row.time >= start && row.time <= end);
  const scoredRows = isLstm ? rows.filter((row) => row[sensorIds[0] + '_predict'] != null) : rows;

  const charts = sensors.map(([id, name, unit]) => ({
    id,
    name,
    unit,
    points: isLstm ? rows.filter((row) => row[id + '_anomaly']) : [],
  }));

  function runLstm() {
    setError('');
    setProgress(0);
    function finish(error) {
      worker.current?.terminate();
      worker.current = null;
      setProgress(null);
      if (error) setError(error);
    }
    try {
      const task = new Worker(new URL('./lstm/predict.worker.js', import.meta.url), { type: 'module' });
      worker.current = task;
      task.onmessage = ({ data }) => {
        if (data.progress != null) {
          setProgress(data.progress);
          return;
        }
        if (data.rows) setResults((previous) => ({ ...previous, LSTM: data.rows }));
        finish(data.error);
      };
      task.onerror = () => finish('Không khởi chạy được LSTM. Vui lòng tải lại trang và thử lại.');
      task.postMessage(file.rows);
    } catch (err) {
      finish(err.message);
    }
  }

  function run() {
    if (isLstm) return runLstm();
    let data = file?.rows;
    if (separateFiles) {
      const byTime = new Map();
      for (const dataset of [files.actual, files.predict]) {
        for (const row of dataset?.rows ?? []) {
          byTime.set(row.time, { ...byTime.get(row.time), ...row });
        }
      }
      data = Array.from(byTime.values()).sort((a, b) => a.time - b.time);
    }
    setResults((previous) => ({ ...previous, [model]: data }));
  }

  function exportPredictions() {
    const series = isLstm ? ['predict', 'anomaly', 'actual'] : ['predict'];
    const keys = series.flatMap((suffix) => sensorIds.map((id) => id + '_' + suffix));
    const lines = [['timestamp', ...keys].join(',')];
    for (const row of scoredRows) {
      const timestamp = '"' + row.timestamp.replaceAll('"', '""') + '"';
      lines.push([timestamp, ...keys.map((key) => row[key])].join(','));
    }
    const csv = new Blob(['\uFEFF', lines.join('\r\n')], { type: 'text/csv;charset=utf-8' });
    const url = URL.createObjectURL(csv);
    const link = document.createElement('a');
    link.href = url;
    link.download = model.replaceAll(' ', '_') + '_predict.csv';
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }

  async function importFile(event) {
    const selected = event.target.files[0];
    event.target.value = '';
    if (!selected) return;
    if (isLstm) {
      setResults((previous) => ({ ...previous, LSTM: undefined }));
      setFiles((previous) => ({ ...previous, LSTM: undefined }));
      setDateRange(null);
    }
    setImporting(true);
    setError('');
    try {
      if (!/\.csv$/i.test(selected.name)) throw new Error('Vui lòng chọn tệp .csv.');
      const series = separateFiles ? importSeries.current : null;
      const text = await selected.text();
      const data = isLstm ? readLstmCsv(text) : readCsv(text, series);
      if (!isLstm) {
        setResults((previous) => ({ ...previous, [model]: undefined }));
        setDateRange(null);
      }
      setFiles((previous) => ({ ...previous, [series ?? model]: { name: selected.name, rows: data } }));
    } catch (err) {
      setError(err.message);
    } finally {
      setImporting(false);
    }
  }

  return (
    <>
      {!separateFiles && (
        <Link className="back-link" to="/weather">
          <ArrowLeftOutlined /> Danh sách trạm
        </Link>
      )}
      <div className="toolbar">
        <h1>{separateFiles ? 'Xem dữ liệu dự đoán' : 'TEST_anomaly_2026'}</h1>
        {!separateFiles && !isLstm && !results[model] && <Tag color="orange">Dữ liệu minh họa</Tag>}
      </div>
      <div className="prediction-page">
        <Card>
          <div className="prediction-controls">
            {separateFiles ? (
              <Dropdown
                trigger={['click']}
                disabled={busy}
                menu={{
                  items: [
                    { key: 'actual', label: 'Import Actual' },
                    { key: 'predict', label: 'Import Predict' },
                  ],
                  onClick: ({ key }) => {
                    importSeries.current = key;
                    input.current.click();
                  },
                }}
              >
                <Button type="default" loading={busy} icon={<UploadOutlined />}>
                  Import <DownOutlined />
                </Button>
              </Dropdown>
            ) : (
              <>
                <Dropdown
                  trigger={['click']}
                  disabled={busy}
                  menu={{
                    selectable: true,
                    selectedKeys: [model],
                    items: ['LSTM', 'Chronos 2'].map((name) => ({ key: name, label: name })),
                    onClick: ({ key }) => {
                      setModel(key);
                      setError('');
                      setDateRange(null);
                    },
                  }}
                >
                  <Button type="default" disabled={busy}>
                    Model: {model} <DownOutlined />
                  </Button>
                </Dropdown>
                <Button
                  type="default"
                  disabled={busy}
                  loading={importing}
                  icon={<UploadOutlined />}
                  onClick={() => input.current.click()}
                >
                  Import CSV
                </Button>
              </>
            )}
            <Button
              type="primary"
              loading={progress !== null}
              disabled={busy || (separateFiles ? !files.actual && !files.predict : !file)}
              onClick={run}
            >
              {progress === null ? 'Run' : `Đang dự đoán ${progress}%`}
            </Button>
            {separateFiles && (
              <Button
                danger
                icon={<DeleteOutlined />}
                disabled={busy || (!files.actual && !files.predict)}
                onClick={() => {
                  setFiles({});
                  setResults({});
                  setError('');
                  setDateRange(null);
                }}
              >
                Delete
              </Button>
            )}
            {!separateFiles && (
              <Button
                type="default"
                icon={<DownloadOutlined />}
                disabled={busy || !results[model] || !scoredRows.length}
                onClick={exportPredictions}
              >
                Export CSV
              </Button>
            )}
            <input hidden type="file" accept=".csv,text/csv" ref={input} onChange={importFile} />
            {separateFiles &&
              ['actual', 'predict'].map(
                (series) =>
                  files[series] && (
                    <Typography.Text key={series}>
                      {series === 'actual' ? 'Actual' : 'Predict'}: {files[series].name}
                    </Typography.Text>
                  ),
              )}
            {file && (
              <Typography.Text>
                {file.name} · {file.rows.length} dòng
              </Typography.Text>
            )}
            <Space wrap style={{ marginInlineStart: 'auto', maxWidth: '100%' }}>
              <DatePicker.RangePicker
                value={dateRange}
                onChange={setDateRange}
                defaultPickerValue={firstTime != null ? [dayjs(firstTime), dayjs(firstTime)] : undefined}
                format="DD/MM/YYYY"
                placeholder={['Từ ngày', 'Đến ngày']}
              />
            </Space>
          </div>
          {isLstm && (!source.length || rows.length > 0) && (
            <Typography.Paragraph type="secondary" style={{ margin: '12px 0 0' }}>
              {source.length ? (
                <>
                  Đã dự đoán {scoredRows.length}/{rows.length} giờ trong khoảng đang xem. Điểm đỏ là giá trị bất
                  thường. <Typography.Link href="#lstm-summary">Xem thống kê</Typography.Link>
                </>
              ) : (
                `CSV theo giờ gồm timestamp, ${features.join(', ')}. LSTM dùng ${lookback} giờ đầu để dự đoán từ giờ thứ ${lookback + 1}.`
              )}
            </Typography.Paragraph>
          )}
          {separateFiles && (
            <Typography.Paragraph type="secondary" style={{ margin: '12px 0 0' }}>
              Nhập tệp Actual và Predict để so sánh theo thời gian. Bạn cũng có thể xem từng tệp riêng.
            </Typography.Paragraph>
          )}
          {error && <Alert style={{ marginTop: 12 }} type="error" showIcon title={error} />}
        </Card>
        {!rows.length && progress === null && (
          <Empty
            description={
              source.length
                ? 'Không có dữ liệu trong khoảng thời gian đã chọn.'
                : file || files.actual || files.predict
                  ? 'Nhấn Run để xem biểu đồ.'
                  : 'Nhập tệp CSV và nhấn Run để xem biểu đồ.'
            }
          />
        )}
        {rows.length > 0 &&
          charts.map((chart) => (
            <SensorChart key={chart.id} chart={chart} rows={rows} scored={scoredRows.length} isLstm={isLstm} />
          ))}
        {isLstm && rows.length > 0 && <AnomalySummary charts={charts} rows={rows} scored={scoredRows.length} />}
      </div>
    </>
  );
}

function SensorChart({ chart, rows, scored, isLstm }) {
  const { id, name, unit, points } = chart;
  const timeFormat = rows.length > 72 ? 'DD/MM' : rows.length <= 24 ? 'HH:mm' : 'DD/MM HH:mm';
  return (
    <Card
      title={name + ' (' + unit + ')'}
      extra={isLstm && <Tag color={points.length ? 'red' : 'default'}>{points.length} bất thường</Tag>}
    >
      <ResponsiveContainer width="100%" height={220}>
        <LineChart data={rows} margin={{ top: 8, right: 16, bottom: 4, left: 0 }}>
          <CartesianGrid strokeDasharray="3 3" vertical={false} />
          <XAxis
            dataKey="timestamp"
            minTickGap={28}
            interval="preserveStartEnd"
            fontSize={12}
            tickFormatter={isLstm ? (value) => dayjs(value).format(timeFormat) : undefined}
          />
          <YAxis width={48} domain={['auto', 'auto']} />
          <Tooltip
            formatter={
              isLstm
                ? (value, label, item) => [
                    Number(value.toFixed(3)) + ' ' + unit,
                    label === 'Actual' && item.payload[id + '_anomaly'] ? 'Actual (bất thường)' : label,
                  ]
                : undefined
            }
          />
          <Legend />
          <Line
            dataKey={id + '_actual'}
            name="Actual"
            stroke="#1677ff"
            strokeWidth={2}
            dot={rows.length === 1}
            isAnimationActive={false}
          />
          <Line
            dataKey={id + '_predict'}
            name="Predict"
            stroke="#c05a00"
            strokeDasharray="6 3"
            strokeWidth={2}
            dot={scored === 1}
            isAnimationActive={false}
          />
          {points.map((row) => (
            <ReferenceDot
              key={row.time}
              x={row.timestamp}
              y={row[id + '_actual']}
              r={4.5}
              fill="#cf1322"
              stroke="white"
              strokeWidth={0.6}
            />
          ))}
        </LineChart>
      </ResponsiveContainer>
    </Card>
  );
}
