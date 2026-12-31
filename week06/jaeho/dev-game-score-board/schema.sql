-- 사용자 테이블: 이름·프로필 (순위표 표시용)
CREATE TABLE IF NOT EXISTS users (
  user_id     VARCHAR(24) PRIMARY KEY,
  name        VARCHAR(64) NOT NULL,
  profile_url VARCHAR(255),
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

-- 게임 서비스가 발급하는 경기. 승리 정당성 검증에 쓴다
CREATE TABLE IF NOT EXISTS matches (
  match_id    CHAR(32) PRIMARY KEY,
  user_id     VARCHAR(24) NOT NULL,
  started_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  finished_at DATETIME(3),
  INDEX (user_id)
);

-- 점수 테이블: 승리 1건 = 1행 (승리 시각 포함). 레디스 장애 시 이걸 재생해 복구
CREATE TABLE IF NOT EXISTS wins (
  id      BIGINT AUTO_INCREMENT PRIMARY KEY,
  month   CHAR(6) NOT NULL,
  user_id VARCHAR(24) NOT NULL,
  points  INT NOT NULL,
  won_at  DATETIME(3) NOT NULL,
  INDEX (month, won_at)
);

-- 이력 저장소: 지난달 순위표를 매달 이쪽으로 옮긴다
CREATE TABLE IF NOT EXISTS leaderboard_history (
  month   CHAR(6) NOT NULL,
  user_id VARCHAR(24) NOT NULL,
  score   INT NOT NULL,
  `rank`  INT NOT NULL,
  PRIMARY KEY (month, user_id)
);
