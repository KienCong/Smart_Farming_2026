import { Card, Grid, Table, Typography } from 'antd';
import { lookback, sensorIds, thresholds } from './inference.js';

const number = new Intl.NumberFormat('vi-VN', { maximumFractionDigits: 3 });
const percent = new Intl.NumberFormat('vi-VN', { style: 'percent', minimumFractionDigits: 2 });
const rate = (count, total) => (total ? percent.format(count / total) : '—');

function details({ id, points, unit }, compact) {
  const columns = [
    { title: 'Thời gian', dataIndex: 'timestamp' },
    { title: 'Actual (' + unit + ')', dataIndex: id + '_actual', render: (value) => number.format(value) },
    { title: 'Predict (' + unit + ')', dataIndex: id + '_predict', render: (value) => number.format(value) },
    {
      title: 'Sai lệch tuyệt đối',
      render: (_, row) => number.format(Math.abs(row[id + '_actual'] - row[id + '_predict'])),
    },
  ];
  const compactColumns = [
    {
      key: 'event',
      render: (_, row) => (
        <>
          <strong>{row.timestamp}</strong>
          <br />
          Actual {number.format(row[id + '_actual'])} · Predict {number.format(row[id + '_predict'])}
          <br />
          Sai lệch {number.format(Math.abs(row[id + '_actual'] - row[id + '_predict']))} {unit}
        </>
      ),
    },
  ];
  return (
    <Table
      rowKey="time"
      columns={compact ? compactColumns : columns}
      dataSource={points}
      size="small"
      showHeader={!compact}
      pagination={{ pageSize: 8, hideOnSinglePage: true, showSizeChanger: false }}
    />
  );
}

const columns = [
  { title: 'Chỉ số', dataIndex: 'name' },
  { title: 'Ngưỡng K × σ', dataIndex: 'limit', align: 'right' },
  { title: 'Tổng giá trị', dataIndex: 'total', align: 'right' },
  { title: 'Đã đánh giá', dataIndex: 'scored', align: 'right' },
  {
    title: 'Bất thường',
    dataIndex: 'count',
    align: 'right',
    render: (count) => (
      <Typography.Text strong type={count ? 'danger' : undefined}>
        {count}
      </Typography.Text>
    ),
  },
  { title: '% trên tổng', align: 'right', render: (_, row) => rate(row.count, row.total) },
  { title: '% trên số đã đánh giá', align: 'right', render: (_, row) => rate(row.count, row.scored) },
];

export default function AnomalySummary({ charts, rows, scored }) {
  const { md } = Grid.useBreakpoint();
  const compactColumns = [
    {
      title: 'Chỉ số',
      key: 'name',
      render: (_, row) => (
        <>
          <strong>{row.name}</strong>
          {row.limit !== '—' && <div>Ngưỡng {row.limit}</div>}
        </>
      ),
    },
    {
      title: 'Bất thường',
      key: 'count',
      align: 'right',
      render: (_, row) => (
        <Typography.Text strong type={row.count ? 'danger' : undefined}>
          {row.count}/{row.total}
          <br />
          {rate(row.count, row.total)}
        </Typography.Text>
      ),
    },
  ];
  const flaggedHours = rows.filter((row) => sensorIds.some((id) => row[id + '_anomaly'])).length;
  const stats = charts.map(({ id, name, unit, points }) => {
    const limit = number.format(thresholds[sensorIds.indexOf(id)]) + ' ' + unit;
    return { id, name, unit, limit, total: rows.length, scored, count: points.length, points };
  });
  const total = rows.length * charts.length;
  const count = stats.reduce((sum, row) => sum + row.count, 0);
  stats.push({
    id: 'total',
    name: 'Tổng cộng',
    limit: '—',
    total,
    count,
    scored: scored * charts.length,
  });
  return (
    <Card id="lstm-summary" title="Thống kê giá trị bất thường">
      <Typography.Paragraph>
        <strong>
          {count}/{total} giá trị bất thường ({rate(count, total)})
        </strong>{' '}
        trong khoảng đã chọn. {flaggedHours}/{rows.length} giờ ({rate(flaggedHours, rows.length)}) có ít nhất một
        giá trị bất thường.
        {!md && scored > 0 && (
          <>
            {' '}
            Trong {scored * charts.length} giá trị đã đánh giá, tỷ lệ bất thường là{' '}
            {rate(count, scored * charts.length)}.
          </>
        )}{' '}
        {lookback} giờ đầu tệp chỉ dùng làm lịch sử.
      </Typography.Paragraph>
      <Table
        rowKey="id"
        columns={md ? columns : compactColumns}
        dataSource={stats}
        pagination={false}
        size={md ? 'middle' : 'small'}
        scroll={md ? { x: 820 } : undefined}
        expandable={{
          expandedRowRender: (row) => (
            <>
              {!md && (
                <p>
                  Đã đánh giá {row.scored} giá trị · Bất thường {rate(row.count, row.scored)}
                </p>
              )}
              {details(row, !md)}
            </>
          ),
          rowExpandable: (row) => !!row.points?.length,
          expandRowByClick: true,
        }}
      />
      <Typography.Paragraph type="secondary" style={{ margin: '12px 0 0' }}>
        Điểm đỏ có |Actual − Predict| vượt ngưỡng. Nhấn dấu + để xem từng giá trị và thời gian.
      </Typography.Paragraph>
    </Card>
  );
}
