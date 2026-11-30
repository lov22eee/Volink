-- 2026-11-30 사용자 결정: 활동 길이 규칙(30~180분)은 서버 검사(ActivityRules, ActivityChangeService)가 지킵니다.
-- DB 제약은 잘못된 값(끝이 시작보다 앞·하루를 넘는 값)을 막는 안전장치로만 두고 12시간까지 넓힙니다.
-- 운영자가 DB에서 직접 정한 시연용 긴 활동(예: 10:00~19:00)이 가능해집니다. 모집글 만들기·일정 바꾸기는 그대로 최대 3시간입니다.
ALTER TABLE activities DROP CHECK ck_activity_duration;
ALTER TABLE activities ADD CONSTRAINT ck_activity_duration CHECK (ends_at > starts_at AND ends_at <= DATE_ADD(starts_at, INTERVAL 12 HOUR));
