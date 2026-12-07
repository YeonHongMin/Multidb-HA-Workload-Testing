# 문서 허브

Multi-Database Load Tester의 문서는 역할에 따라 `planning`, `guides`, `reference`로 구분한다. 루트에는 프로젝트 진입점인 [README.md](../README.md)와 릴리스 기록인 [CHANGELOG.md](../CHANGELOG.md)만 둔다.

## 현재 상태

- 제품 버전: **0.2.9** (`java/pom.xml` 기준)
- PRO-PRJ 단계: 기존 구현을 문서화한 **구현 및 실서버 검증 단계**
- 현재 작업: [08-tasks.md](planning/08-tasks.md)
- 완료된 Tibero 검증: Tibero 6/7 SID·service-name 접속과 16 테이블 `io-intensive` UPDATE 0/100/20%
- 남은 검증: PostgreSQL·DB2·SingleStore 실서버

기존 문서를 PRO-PRJ 경로에 맞춰 이관했으므로, 과거에 해당 스킬들의 인터뷰를 순차 수행했다는 의미는 아니다. 현재 제품은 CLI이며 화면 설계 산출물(`03-user-flow`, `05-design-system`, `06-screens`)과 화면 단위 YAML 명세는 만들지 않는다.

## 기획·설계

| 문서 | 내용 |
|---|---|
| [00-project-context.md](planning/00-project-context.md) | 프로젝트 배경, 현재 상태, 제약과 다음 단계 |
| [01-prd.md](planning/01-prd.md) | 기존 구현에서 역추출한 제품 요구사항과 수락 기준 |
| [02-trd.md](planning/02-trd.md) | 기술 요구사항과 아키텍처 |
| [07-coding-convention.md](planning/07-coding-convention.md) | 코딩 에이전트 지침, 빌드 규칙, 유지해야 할 동작 제약 |
| [08-tasks.md](planning/08-tasks.md) | 다중 테이블·I/O 프로파일 구현 작업과 검증 체크리스트 |
| [workload-plan.md](planning/workload-plan.md) | 워크로드 설계 근거, DB별 측정 결과, 로그 위치와 출처 |
| [task-history.md](planning/task-history.md) | 과거 작업과 장기 로드맵; 현재 진행 상태는 08-tasks가 기준 |

## 사용 가이드

| 문서 | 내용 |
|---|---|
| [readme-ko.md](guides/readme-ko.md) | 한국어 빠른 시작·전체 옵션 |
| [user-manual.md](guides/user-manual.md) | 설치, DB 준비, 실행과 결과 해석 |
| [performance-tuning.md](guides/performance-tuning.md) | 성능 튜닝 |
| [troubleshooting.md](guides/troubleshooting.md) | 연결·실행·성능 문제 해결 |

## 기술 참조

| 문서 | 내용 |
|---|---|
| [api.md](reference/api.md) | Java 인터페이스, 클래스와 CLI 참조 |
| [project-structure.md](reference/project-structure.md) | 소스·문서 디렉터리와 실행 흐름 |

## 관리 규칙

- 현재 진행 작업은 `planning/08-tasks.md`, 상세 측정 근거는 `planning/workload-plan.md`에 기록한다.
- 릴리스 기능 이력은 루트 `CHANGELOG.md`에 남긴다. 장기 계획과 과거 작업은 `planning/task-history.md`에 보존한다.
- 버전·지원 DB·CLI 옵션이 바뀌면 `java/pom.xml`, 실행 스크립트, 루트 README, TRD와 관련 가이드를 함께 갱신한다.
- 비밀번호, 결과 JSON/CSV, 원시 로그와 `java/target` 산출물은 문서나 커밋에 포함하지 않는다. 실제 비밀번호 대신 `<password>` 같은 자리 표시자를 사용한다.
