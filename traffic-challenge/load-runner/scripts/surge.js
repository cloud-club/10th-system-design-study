// @title 폭주 트래픽
// @description 팀마다 10분 동안 초당 2회 방문을 시작해요. 상품 목록·상세·접속·거래액을 조회하고 방문 5회당 테스트 주문 1건을 생성해요.

import { rehearsal, visitStore } from './lib/store-visit.js';

export const options = rehearsal(2, 1, 12);
export default visitStore;
