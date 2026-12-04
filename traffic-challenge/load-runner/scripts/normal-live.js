// @title 평상시 트래픽 (10분)
// @description 팀당 초당 5회 방문을 10분간 유지합니다. 방문 5회마다 주문 1건을 시도합니다.
import { rehearsal, visitStore } from './lib/store-visit.js';

export const options = rehearsal(5, 1, 100);
export default visitStore;
