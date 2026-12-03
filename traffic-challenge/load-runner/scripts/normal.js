// @title 평상시 트래픽
// @description 팀마다 10분 동안 2초에 1회 방문을 시작해요. 상품 목록·상세·접속·거래액을 조회하고 방문 5회당 테스트 주문 1건을 생성해요.

import { rehearsal, visitStore } from './lib/store-visit.js';

export const options = rehearsal(1, 2, 4);
export default visitStore;
