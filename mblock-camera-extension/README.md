# Alpha Mini Camera for mBlock

Chrome extension này chèn camera Alpha Mini vào ô preview góc trái của
`https://ide.mblock.cc/`. Extension không sửa source mBlock và không điều khiển
mBot; nó chỉ hiển thị iframe camera từ relay đang chạy trên PC.

## Cài nhanh

1. Chạy Alpha Camera Launcher và kiểm tra camera tại
   `http://127.0.0.1:8765/mbot/`.
2. Mở `chrome://extensions`.
3. Bật **Developer mode**.
4. Chọn **Load unpacked**.
5. Chọn thư mục `mblock-camera-extension`.
6. Reload trang mBlock.

Nếu mBlock đã mở trước khi relay chạy, reload mBlock sau khi camera sẵn sàng.
