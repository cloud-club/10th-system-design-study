// @title 공식 폭주 테스트 (15분)
// @description 팀당 초당 방문을 평시 5회, 폭주 40회, 회복 5회로 각각 5분간 유지합니다. 방문 5회마다 주문 1건을 시도합니다.
import { visitStore } from './lib/store-visit.js';

const normalRate = 5;
const surgeRate = 40;

export const options = {
  scenarios: {
    visits: {
      executor: 'ramping-arrival-rate',
      startRate: normalRate,
      timeUnit: '1s',
      stages: [
        { duration: '5m', target: normalRate },
        { duration: '0s', target: surgeRate },
        { duration: '5m', target: surgeRate },
        { duration: '0s', target: normalRate },
        { duration: '5m', target: normalRate },
      ],
      env: { TARGET_VISITS_PER_SECOND: String(normalRate), SURGE_VISITS_PER_SECOND: String(surgeRate) },
      preAllocatedVUs: 100,
      maxVUs: 200,
      gracefulStop: '30s',
    },
  },
  thresholds: { checks: ['rate==1'], dropped_iterations: ['count==0'] },
};
export default visitStore;
