# React + Vite

This template provides a minimal setup to get React working in Vite with HMR and some ESLint rules.

Currently, two official plugins are available:

- [@vitejs/plugin-react](https://github.com/vitejs/vite-plugin-react/blob/main/packages/plugin-react) uses [Oxc](https://oxc.rs)
- [@vitejs/plugin-react-swc](https://github.com/vitejs/vite-plugin-react/blob/main/packages/plugin-react-swc) uses [SWC](https://swc.rs/)

## React Compiler

The React Compiler is not enabled on this template because of its impact on dev & build performances. To add it, see [this documentation](https://react.dev/learn/react-compiler/installation).

## Expanding the ESLint configuration

If you are developing a production application, we recommend using TypeScript with type-aware lint rules enabled. Check out the [TS template](https://github.com/vitejs/vite/tree/main/packages/create-vite/template-react-ts) for information on how to integrate TypeScript and [`typescript-eslint`](https://typescript-eslint.io) in your project.

## LSTM trong TEST_anomaly_2026

Mở `/weather/test-anomaly-2026`, chọn **LSTM**, nhập CSV theo giờ rồi nhấn **Run**.
Tệp cần ít nhất 49 mốc liên tiếp, mỗi mốc có đủ 5 giá trị số.

```csv
timestamp,Temperature,RH,Rain,Radiation,Wind
2023-11-01 00:00:00,21.0,100.0,0.0,0.0,0.3
```

Trình duyệt chạy model trong Web Worker. CSV ở trên máy người dùng.
Trọng số được phân phối cùng ứng dụng và có thể tải xuống từ trình duyệt.

Mỗi dự báo dùng 48 giờ trước đó. Với từng chỉ số, nếu
`|Actual − Predict| > K × σ` thì biểu đồ đánh dấu đỏ và cửa sổ tiếp theo dùng
giá trị dự đoán thay cho giá trị bất thường. Bảng tính tỷ lệ trên tổng số
giá trị trong khoảng đang xem và trên số giá trị có dự báo. Bộ lọc ngày
chỉ thay đổi phần hiển thị và xuất CSV. Tệp xuất gồm các giờ có dự báo,
với các cột `*_predict`, `*_anomaly` và `*_actual`.

### Cập nhật trọng số

Đã có sẵn bản chuyển đổi của model trong `src/pages/Weather/lstm`.
Khi thay model cùng kiến trúc Keras 3, dùng Python có `h5py` và `numpy`
để xuất lại trọng số và hai tệp cấu hình từ thư mục `CassavaFE`.

```sh
python3 scripts/export_lstm.py finetuned_best.weights.h5 scaler_and_config.json best_k.json
node --test tests/weatherLstm.test.js
npm run build
```

Các dự báo tham chiếu trong bài kiểm thử lấy từ model gốc bằng Keras.
Khi thay model, đối chiếu lại các giá trị này với Keras trước khi cập nhật.
