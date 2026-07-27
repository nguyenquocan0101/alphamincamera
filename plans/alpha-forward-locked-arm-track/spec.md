# Spec: Alpha đi tới với pose tay cố định

**Date:** 2026-07-26
**Status:** Ready

---

## Problem Statement

Action `move_forward_avatar` hiện làm cả chân và tay chuyển động. Việc gửi lệnh motor tay song song với action gây tranh chấp điều khiển và làm robot giật; cần một custom action giữ nguyên gait gốc nhưng khóa tay theo pose local do người dùng chọn.

---

## User Stories

- **[P1]** Là người vận hành, tôi muốn chọn một pose local rồi giữ W để robot đi tới trong khi tay giữ pose đó.
  Accepted when: trong toàn bộ lần chạy, motor tay 1–4 dùng góc của pose được chọn và không nhận track tay nguyên bản.

- **[P1]** Là người vận hành, tôi muốn thả W để robot dừng mà không cần chờ hết action.
  Accepted when: yêu cầu dừng custom action được gửi trong vòng 100 ms sau sự kiện nhả W và robot không tự chạy lại từ callback muộn.

- **[P2]** Là người vận hành, tôi muốn giữ W lâu mà không gặp khe dừng giữa các action ngắn.
  Accepted when: một lần bắt đầu chạy một gait phase-safe dài 30,6 giây mà không khởi động lại
  action theo từng bước ngắn.

- **[P3]** _(Ngoài phạm vi hiện tại: áp dụng trình sửa track cho mọi system action.)_

---

## Functional Requirements

1. FR-01: Nguồn action phải là bản sao của `/system/files/actions/move_forward_avatar.ubx`; tuyệt đối không sửa hoặc ghi đè file dưới `/system`.
2. FR-02: Trước khi phát triển parser, phải sao chép nguyên trạng action sang `/sdcard/customize/actions`, xác nhận SDK liệt kê và chạy bản sao giống action gốc.
3. FR-03: Bộ xử lý UBX chỉ thay track của motor tay 1, 2, 3 và 4 bằng bốn góc thuộc pose local đang được chọn.
4. FR-04: Track motor chân, thân, hông và đầu phải được giữ nguyên theo action gốc.
5. FR-05: Custom action phải chứa 30,6 giây chuyển động liên tục trong một lượt phát, không nối
   bằng các lần gọi action ngắn từ relay. Mốc này được người vận hành duyệt vì đúng ranh giới
   `intro + 13 chu kỳ gait hoàn chỉnh + outro`; 30,0 giây sẽ cắt giữa chu kỳ.
6. FR-06: Điểm nối chu kỳ gait phải cùng pha; không được chèn frame đứng hoặc reset pose giữa các chu kỳ.
7. FR-07: Khi nhấn W từ trạng thái nghỉ, browser gửi đúng một start có `holdId` và pose đang chọn; Android tạo hoặc chọn managed custom action tương ứng rồi phát đúng một lần.
8. FR-08: Khi thả W hoặc mất focus, browser gửi release nếu transport còn hoạt động; khi WebSocket đóng, lease hết hạn hoặc authority bị thu hồi, Android authority phải tự gọi stop custom action. Callback kết thúc cũ không được khởi động lại chuyển động.
9. FR-09: Nếu pose local không tồn tại, thiếu đủ motor 1–4, UBX không hợp lệ hoặc SDK từ chối file, hệ thống không được chạy action gốc thay thế một cách âm thầm.
10. FR-10: Tên/file custom action phải có định danh ổn định theo action nguồn và bốn góc tay để có thể tái sử dụng mà không tạo file trùng lặp.
11. FR-11: UI phải hiển thị action đang dùng, tên pose tay, trạng thái tạo/nạp custom action và lỗi từ SDK.
12. FR-12: Action gốc và các action local hiện có phải tiếp tục hoạt động như trước.

---

## Non-Functional Requirements

- Performance: thời gian từ nhấn W đến gửi lệnh bắt đầu không quá 300 ms khi custom action đã được tạo; yêu cầu stop được gửi không quá 100 ms sau khi thả W.
- Safety: chỉ thử nghiệm khi robot ở khu vực trống; mọi đường thoát phiên điều khiển đều phải gọi stop.
- Integrity: SHA-256 của file system action phải được ghi nhận trước khi xử lý và không thay đổi sau thử nghiệm.
- Compatibility: custom action phải được SDK hiện tại nhận qua API custom action và không yêu cầu sửa APK hệ thống.

---

## Success Criteria

- [ ] Bản sao UBX không chỉnh sửa xuất hiện trong custom action list và phát thành công trên robot.
- [ ] Robot đi tới liên tục 30,6 giây bằng một lượt custom action, không có khoảng dừng do gọi lại action ngắn.
- [ ] Góc mục tiêu của motor 1–4 khớp pose local được chọn trong toàn bộ track đã tạo.
- [ ] Không có lệnh MotorApi tay chạy song song trong lúc custom action đang phát.
- [ ] Thả W ở ba mốc 2 giây, 10 giây và 25 giây đều dừng, không có callback muộn làm robot đi lại.
- [ ] File `/system/files/actions/move_forward_avatar.ubx` giữ nguyên SHA-256 trước và sau thử nghiệm.
- [ ] Action local cũ và camera vẫn hoạt động sau thay đổi.

---

## Out of Scope

- Ghi đè hoặc sửa phân vùng `/system` của robot.
- Tạo gait mới hoàn toàn từ các lệnh motor rời.
- Sửa track tay cho toàn bộ catalog action trong phiên bản đầu.
- Tự cân bằng robot dựa trên IMU hoặc camera.

---

## Assumptions

- Pose local được chọn luôn cung cấp góc hợp lệ cho motor 1–4.
- SDK chấp nhận file UBX sao chép dưới một tên custom action mới.
- Action gốc có dữ liệu frame đủ để nhận diện và lặp chu kỳ gait mà không thay đổi track chân.
- Robot được đặt trong khu vực an toàn trong toàn bộ hardware test.
