import React, { useEffect, useMemo, useState } from 'react';
import { Alert, Button, Card, Col, DatePicker, Empty, Row, Select, Space, Spin, Table, Tag, Typography, message } from 'antd';
import { DownloadOutlined, ReloadOutlined } from '@ant-design/icons';
import { LineChart, Line, XAxis, YAxis, CartesianGrid, Tooltip, Legend, ResponsiveContainer } from 'recharts';
import dayjs from 'dayjs';
import api from '../../../services/api';

const { RangePicker } = DatePicker;
const WEATHER = ['Rad', 'Rain', 'Humid', 'Temp', 'Wind'];
const FIELDS = ['Field1', 'Field2', 'Field3', 'Field4'];
const fmt = v => v ? dayjs(v).format('DD/MM/YYYY HH:mm:ss') : '—';
const stateTag = s => <Tag color={s === 'Error' || s === 'No ACK' || s === 'No Data' ? 'red' : 'green'}>{s || 'OK'}</Tag>;

export default function SensorStatusTab() {
  const [current, setCurrent] = useState({ sensors: [], watchdogs: [] });
  const [history, setHistory] = useState([]);
  const [station, setStation] = useState('Weather');
  const [sensor, setSensor] = useState('ALL');
  const [range, setRange] = useState([dayjs().subtract(7, 'day'), dayjs()]);
  const [loading, setLoading] = useState(false);
  const load = async () => {
    setLoading(true);
    try {
      const [c, h] = await Promise.all([
        api.get('/api/sensor-alerts/current'),
        api.get('/api/sensor-alerts/history', { params: { startDate: range[0].format('YYYY-MM-DD'), endDate: range[1].format('YYYY-MM-DD'), station } })
      ]);
      setCurrent(c.data || { sensors: [], watchdogs: [] }); setHistory(h.data || []);
    } catch (e) { message.error('Không tải được trạng thái cảm biến: ' + (e.response?.data?.message || e.message)); }
    finally { setLoading(false); }
  };
  useEffect(() => { load(); }, []); // initial load; filters are applied by the button

  const sensorRows = station === 'Weather' ? WEATHER.map(s => ({ key: s, sensor: s })) : ['Humid30', 'Humid60'].map(s => ({ key: s, sensor: s }));
  const getSensor = name => current.sensors?.find(x => x.station === station && x.sensor === name);
  const wd = current.watchdogs?.find(x => x.station === station) || { status: 'OK' };
  const columns = [
    { title: 'Cảm biến', dataIndex: 'sensor', width: 110 },
    { title: 'Sensor status', render: (_, r) => stateTag(getSensor(r.sensor)?.status || 'OK') },
    { title: 'Alert start', render: (_, r) => fmt(getSensor(r.sensor)?.alertStart) },
    { title: 'Alert end', render: (_, r) => fmt(getSensor(r.sensor)?.alertEnd) },
    { title: 'Watchdog status', render: (_, r, index) => index === 0 ? { children: stateTag(wd.status || 'OK'), props: { rowSpan: sensorRows.length } } : { children: null, props: { rowSpan: 0 } } },
    { title: 'Watchdog alert start', render: (_, r, index) => index === 0 ? { children: fmt(wd.alertStart), props: { rowSpan: sensorRows.length } } : { children: null, props: { rowSpan: 0 } } },
    { title: 'Watchdog alert end', render: (_, r, index) => index === 0 ? { children: fmt(wd.alertEnd), props: { rowSpan: sensorRows.length } } : { children: null, props: { rowSpan: 0 } } },
  ];

  const chartData = useMemo(() => {
    const selected = history.filter(x => sensor === 'ALL' || x.sensor === sensor);
    const events = [];
    selected.forEach(x => {
      events.push({ time: x.startTime, sensor: x.sensor, value: 1 });
      if (x.endTime) events.push({ time: x.endTime, sensor: x.sensor, value: 0 });
    });
    const byTime = new Map();
    events.sort((a,b) => new Date(a.time)-new Date(b.time)).forEach(e => {
      const key = dayjs(e.time).format('YYYY-MM-DD HH:mm:ss');
      const row = byTime.get(key) || { time: key };
      row[e.sensor] = e.value; byTime.set(key,row);
    });
    return [...byTime.values()];
  }, [history, sensor]);

  const exportCsv = async () => {
    try {
      const res = await api.get('/api/sensor-alerts/export', { params: { startDate: range[0].format('YYYY-MM-DD'), endDate: range[1].format('YYYY-MM-DD'), station }, responseType: 'blob' });
      const url = URL.createObjectURL(new Blob([res.data], { type: 'text/csv;charset=utf-8' }));
      const a = document.createElement('a'); a.href = url; a.download = `sensor-alert-${station}-${range[0].format('YYYYMMDD')}-${range[1].format('YYYYMMDD')}.csv`; a.click(); URL.revokeObjectURL(url);
    } catch (e) { message.error('Xuất CSV thất bại: ' + e.message); }
  };

  return <Spin spinning={loading}>
    <Space direction="vertical" size="large" style={{ width: '100%' }}>
      <Typography.Title level={4}>Trạng thái cảm biến và kết nối</Typography.Title>
      <Alert type="info" showIcon message="Sensor Alert theo dõi từng cảm biến. Watchdog Alert là trạng thái kết nối chung của cả trạm." />
      <Card title="Bảng trạng thái">
        <Space wrap style={{ marginBottom: 16 }}>
          <Select value={station} onChange={v => { setStation(v); setSensor('ALL'); }} options={[{value:'Weather',label:'Weather'}, ...FIELDS.map(x=>({value:x,label:x}))]} style={{width:150}} />
          <Button icon={<ReloadOutlined />} onClick={load}>Làm mới</Button>
        </Space>
        <Table size="middle" bordered pagination={false} dataSource={sensorRows} columns={columns} />
      </Card>
      <Card title="Lịch sử lỗi cảm biến (chỉ Sensor Alert)">
        <Row gutter={[12,12]} align="middle">
          <Col><RangePicker value={range} onChange={v => v && setRange(v)} /></Col>
          <Col><Select value={sensor} onChange={setSensor} style={{width:150}} options={[{value:'ALL',label:'Tất cả cảm biến'}, ...sensorRows.map(x=>({value:x.sensor,label:x.sensor}))]} /></Col>
          <Col><Button type="primary" onClick={load}>Xem biểu đồ</Button></Col>
          <Col><Button icon={<DownloadOutlined />} onClick={exportCsv}>Xuất CSV</Button></Col>
        </Row>
        {chartData.length ? <div style={{height:360, marginTop:24}}><ResponsiveContainer width="100%" height="100%"><LineChart data={chartData} margin={{top:10,right:20,left:0,bottom:45}}>
          <CartesianGrid strokeDasharray="3 3" /><XAxis dataKey="time" angle={-25} textAnchor="end" interval="preserveStartEnd" /><YAxis domain={[0,1]} ticks={[0,1]} tickFormatter={v=>v===1?'Error':'OK'} /><Tooltip /><Legend />
          {(sensor==='ALL' ? sensorRows.map(x=>x.sensor) : [sensor]).map((name)=><Line key={name} type="stepAfter" dataKey={name} name={name} connectNulls isAnimationActive={false} dot />)}
        </LineChart></ResponsiveContainer></div> : <Empty description="Chưa có lịch sử lỗi trong khoảng thời gian này" style={{margin:32}} />}
      </Card>
    </Space>
  </Spin>;
}
