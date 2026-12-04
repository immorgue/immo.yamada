# immo.yamada 수정본 안내

이 수정본은 제공된 GitHub Actions 빌드 로그에서 확인된 `TileGrid` / `PanelSession` 간 API 불일치와 `TileLayout` / `GridPreferences` 연결 오류를 우선 정리한 테스트용 소스입니다.

## 변경 사항
- `TileGrid` 생성자를 현재 `PanelSession`이 전달하는 `GridPreferences`, `ResizeSpring.Api`, `NativeReflow`, 폴더 스프링 API, 잠금/해제 콜백 구조에 맞춤
- `TileAppearance`, `LayoutReflow`, `FolderSpringApi`, `TilePreferences` 등 현재 소스에 존재하지 않는 타입 참조를 실제 구현 타입으로 연결
- `TileLayout`에 열/행 호환 메서드와 `Cell.col()` / `Cell.bottom()` / `firstFree()` 호환 API 추가
- `GridPreferences`에 저장된 셀 조회, 전체 레이아웃 저장, 폴더 위치 저장 어댑터 추가
- 크기 조절 종료 애니메이션을 현재 구현에서 사용 가능한 `ValueAnimator` 기반으로 연결
- `PanelSession`이 사용하는 설정/잠금/타일 이름/플러그인 호스트/리스닝/폴더 앵커/스와이프/정리 API 연결
- 폴더 오버레이의 잘못된 `folderHost` 참조 수정
- `TileSource.isNativeSlider()` 기본 계약 추가

## 검증 상태
- 소스의 괄호 균형 및 수정 대상 참조를 정적 확인했습니다.
- 이 실행 환경은 Gradle 9.6.0 배포 파일을 다운로드해야 하지만 `services.gradle.org` DNS 연결이 되지 않아 Android 빌드/컴파일을 실행하지 못했습니다.
- 따라서 이 ZIP은 GitHub Actions에서 빌드 확인이 필요한 테스트 소스이며, 빌드 성공을 보증하지 않습니다.
