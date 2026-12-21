"""architecture.svg를 만든다. 실행: python3 docs/diagrams/make_architecture.py
그림을 고칠 때는 이 파일을 고치고 다시 실행한다. AWS 아이콘은 aws-icons.svgfrag에 있다.
실선 = 지금 구현된 것, 점선 + '예정' = 아직 안 한 것.
"""
from pathlib import Path

HERE = Path(__file__).parent
W, H = 1520, 1270
INK, SUB, LINE = "#172944", "#4a6079", "#d2deec"
BLUE, PURPLE, TEAL, BROWN, GRAY = "#265187", "#774889", "#087875", "#a95017", "#8aa0b8"

# 24x24 선 아이콘 (AWS 아이콘이 없는 것)
GLYPH = {
    "csv": '<path d="M14 3H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V9z"/><path d="M14 3v6h6"/><path d="M8 13h8M8 17h8M12 13v4"/>',
    "key": '<rect x="8" y="2" width="8" height="4" rx="1"/><path d="M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2"/><path d="m9 14 2 2 4-4"/>',
    "load": '<path d="M12 3v12"/><path d="m7 10 5 5 5-5"/><path d="M5 21h14"/>',
    "flask": '<path d="M9 3h6"/><path d="M10 3v6L4.5 18.5A1.7 1.7 0 0 0 6 21h12a1.7 1.7 0 0 0 1.5-2.5L14 9V3"/>',
    "list": '<path d="M8 6h13M8 12h13M8 18h13"/><circle cx="3.5" cy="6" r="1"/><circle cx="3.5" cy="12" r="1"/><circle cx="3.5" cy="18" r="1"/>',
    "target": '<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="5"/><circle cx="12" cy="12" r="1"/>',
    "report": '<path d="M14 3H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V9z"/><path d="M14 3v6h6"/><path d="M8 13h8M8 17h5"/>',
    "ai": '<path d="M12 3l1.9 5.1L19 10l-5.1 1.9L12 17l-1.9-5.1L5 10l5.1-1.9z"/><path d="M19 15l.8 2.2L22 18l-2.2.8L19 21l-.8-2.2L16 18l2.2-.8z"/>',
    "bell": '<path d="M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9"/><path d="M10.3 21a1.9 1.9 0 0 0 3.4 0"/>',
    "seed": '<path d="M4 9h16M4 15h16M10 3 8 21M16 3l-2 18"/>',
    "play": '<path d="m7 4 13 8-13 8z"/>',
    "table": '<rect x="3" y="4" width="18" height="16" rx="2"/><path d="M3 10h18M9 4v16"/>',
    "branch": '<circle cx="6" cy="5" r="2"/><circle cx="6" cy="19" r="2"/><circle cx="18" cy="8" r="2"/><path d="M6 7v10M18 10c0 4-6 4-10 7"/>',
    "box": '<path d="M21 8 12 3 3 8v8l9 5 9-5z"/><path d="M3 8l9 5 9-5M12 13v8"/>',
    "sync": '<path d="M21 12a9 9 0 0 1-15.5 6.2L3 16"/><path d="M3 21v-5h5"/><path d="M3 12a9 9 0 0 1 15.5-6.2L21 8"/><path d="M21 3v5h-5"/>',
    "chart": '<path d="M3 3v18h18"/><path d="m7 15 4-4 3 3 6-6"/>',
    "trace": '<path d="M4 6h10M8 12h10M12 18h8"/><circle cx="4" cy="6" r="1"/><circle cx="8" cy="12" r="1"/><circle cx="12" cy="18" r="1"/>',
    "server": '<rect x="3" y="4" width="18" height="7" rx="2"/><rect x="3" y="13" width="18" height="7" rx="2"/><path d="M7 7.5h.01M7 16.5h.01"/>',
}

out = []
add = out.append


def text(x, y, s, cls, fill=INK, anchor="start"):
    add(f'<text x="{x}" y="{y}" class="{cls}" fill="{fill}" text-anchor="{anchor}">{s}</text>')


def icon(x, y, name, size):
    """name이 icon-으로 시작하면 AWS 아이콘, 아니면 회색 칸 안의 선 아이콘."""
    if name.startswith("icon-"):
        add(f'<use x="{x}" y="{y}" width="{size}" height="{size}" xlink:href="#{name}"/>')
    else:
        add(f'<rect x="{x}" y="{y}" width="{size}" height="{size}" rx="8" fill="#f2f5fa" stroke="#e2e9f3"/>')
        g = size * 0.58
        o = (size - g) / 2
        add(f'<svg x="{x + o}" y="{y + o}" width="{g}" height="{g}" viewBox="0 0 24 24" fill="none" stroke="{BLUE}" '
            f'stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">{GLYPH[name]}</svg>')


def card(x, y, w, h, ic, label, small, planned=False, isize=38, dashed=False):
    """planned: 점선 + '예정' 표시. dashed: 점선만 (레인 전체가 예정일 때)."""
    if dashed:
        add(f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="10" fill="#fbfcfe" stroke="{GRAY}" stroke-dasharray="6 5"/>')
    elif planned:
        add(f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="10" fill="#fbfcfe" stroke="{GRAY}" stroke-dasharray="6 5"/>')
        add(f'<rect x="{x + w - 52}" y="{y + 10}" width="40" height="22" rx="11" fill="#eef1f6"/>')
        text(x + w - 32, y + 26, "예정", "micro", SUB, "middle")
    else:
        add(f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="10" fill="white" stroke="{LINE}"/>')
    icon(x + 13, y + (h - isize) / 2, ic, isize)
    tx = x + 13 + isize + 11
    text(tx, y + h / 2 - 4, label, "label", SUB if planned else INK)
    text(tx, y + h / 2 + 17, small, "small", SUB)


def arrow(d, color=BLUE, dash=None, marker="b"):
    da = f' stroke-dasharray="{dash}"' if dash else ""
    add(f'<path d="{d}" fill="none" stroke="{color}" stroke-width="2"{da} marker-end="url(#a-{marker})"/>')


def column(x, y, w, h, fill, stroke, title, color):
    add(f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="12" fill="{fill}" stroke="{stroke}"/>')
    text(x + 17, y + 27, title, "tier", color)


def pill(cx, y, w, s, fill, color):
    add(f'<rect x="{cx - w / 2}" y="{y}" width="{w}" height="26" rx="13" fill="{fill}"/>')
    text(cx, y + 18, s, "micro", color, "middle")


def lane(y, h, title, color, steps, step_w, dash_color, planned=False, arrows=True):
    """planned 레인에서도 단계 끝에 True를 붙이면 그 단계는 실선(구현됨)."""
    stroke = {BROWN: "#e2d6cb", TEAL: "#cfe3e2"}.get(color, "#c8d7ed")
    add(f'<rect x="43" y="{y}" width="1434" height="{h}" rx="16" fill="white" stroke="{stroke}"/>')
    text(63, y + 36, title, "section", color)
    cy = y + 62
    x = 63
    for i, (ic, label, small, *done) in enumerate(steps):
        card(x, cy, step_w, 66, ic, label, small, isize=34, dashed=planned and not done)
        if arrows and i < len(steps) - 1:
            arrow(f"M{x + step_w + 4} {cy + 33}H{x + step_w + 26}", dash_color, "6 5", "t" if color == TEAL else "o")
        x += step_w + 30


# ---------- 머리말 ----------
text(43, 57, "CloudBill Guard 아키텍처", "title")
text(45, 91, "AWS 청구 데이터(CUR) 정산 검증 · 비용 이상 탐지 · 가짜 데이터와 정답지로 탐지율 측정", "small", SUB)
add(f'<rect x="1136" y="38" width="340" height="39" rx="20" fill="#e9f0fa" stroke="#c8d7ed"/>')
text(1306, 63, "지금: 로컬 실행 · 로컬 K3s 서빙  ·  AWS 배포는 예정", "micro", BLUE, "middle")

# ---------- 1. 데이터 흐름 ----------
add(f'<rect x="43" y="118" width="1434" height="592" rx="18" fill="white" stroke="#9ab0c9"/>')
text(63, 156, "데이터 흐름", "section")
text(1457, 156, "Spring Boot 명령: load-fake · load-cur · validate · score", "small", SUB, "end")

top, bottom = 176, 690
column(63, top, 300, bottom - top, "#eff6e9", "#c6d8b7", "입력", "#3e5a34")
column(383, top, 300, bottom - top, "#e9f6f8", "#bedade", "적재", "#205964")
column(703, top, 330, bottom - top, "#f3eff9", "#d6c8e4", "검증 규칙 · SQL 파일 7개", "#5e4679")
column(1053, top, 404, bottom - top, "#f2f7ff", "#cedbed", "결과", BLUE)

# 입력
card(79, 222, 268, 68, "csv", "가짜 데이터 생성기", "CUR 2.0 형식 · 시드 고정")
card(79, 306, 268, 68, "icon-s3", "Amazon S3", "CUR 2.0 · 실제 청구 내역", planned=True)
card(79, 420, 268, 68, "key", "정답지", "심은 오류 7종의 위치")
text(81, 520, "생성기 CSV와 실제 CUR 파일이", "small", "#3e5a34")
text(81, 543, "같은 적재기를 지난다", "small", "#3e5a34")

# 적재
card(399, 222, 268, 68, "load", "CSV 적재기", "한 줄씩 읽어 5,000행씩")
card(399, 346, 268, 76, "icon-rds", "MySQL 8.4", "지금 로컬 · RDS로 옮길 예정", isize=43)
pill(533, 436, 250, "결제 계정·청구 기간 단위로 교체", "#dceff2", "#205964")
card(399, 486, 268, 62, "flask", "테스트 전용 DB", "cloudbill_test", isize=34)

# 검증 규칙
rules = [
    ("R0", "총액 대사", "명세서 총액 = 내역 합계"),
    ("R1", "중복 청구", "같은 내역이 두 번 이상"),
    ("R2", "누락 일자", "매일 있던 청구가 빠짐"),
    ("R3", "단가 불일치", "그날 유효한 단가와 비교"),
    ("R4", "태그 없는 비용", "프로젝트에 배분 불가"),
    ("R5", "크레딧·할인 반영", "약정 할인율과 실제 크레딧"),
    ("A1", "비용 급증", "직전 7일 평균 대비 3배·2배"),
]
for i, (code, name, desc) in enumerate(rules):
    y = 218 + i * 58
    add(f'<rect x="719" y="{y}" width="298" height="52" rx="10" fill="white" stroke="{LINE}"/>')
    chip = "#ED7100" if code == "A1" else PURPLE
    add(f'<rect x="731" y="{y + 14}" width="40" height="24" rx="6" fill="{chip}"/>')
    text(751, y + 31, code, "micro", "white", "middle")
    text(783, y + 22, name, "label")
    text(783, y + 42, desc, "small", SUB)

# 결과
card(1069, 222, 372, 68, "list", "발견 사항", "validation_finding · 금액 영향 순")
card(1069, 316, 372, 68, "target", "채점기 · score", "정답지와 대조 · 탐지율 · 오탐 · 처리 시간")
text(1071, 418, "리포트와 알림", "micro", SUB)
card(1069, 428, 372, 62, "report", "월별 리포트", "계정·서비스별 합계 · 전월 대비", isize=34)
card(1069, 502, 372, 62, "ai", "AI 요약 + SQL 검증", "Haiku 5.5 또는 로컬 Qwen · 숫자를 DB와 대조", isize=34)
card(1069, 576, 372, 62, "bell", "Amazon SNS 알림", "CloudWatch 경보 → 메일", planned=True, isize=34)

# 화살표
arrow("M347 256H395")                                   # 생성기 → 적재기
arrow("M347 340H373V266H395", GRAY, "6 5", "g")         # S3 → 적재기 (예정)
arrow("M533 290V342")                                   # 적재기 → MySQL
arrow("M667 384H713")                                   # MySQL → 규칙
text(690, 376, "SQL", "micro", BLUE, "middle")
arrow("M1017 256H1065")                                 # 규칙 → 발견 사항
arrow("M1255 290V312")                                  # 발견 사항 → 채점기
arrow("M347 454H373V672H1043V350H1065", PURPLE, "6 5", "p")  # 정답지 → 채점기 (열 사이 빈 공간으로)
pill(700, 659, 360, "정답지는 채점에만 쓴다 · 검증 규칙은 읽지 않는다", "#efe6f4", PURPLE)

# ---------- 2. score 명령 ----------
lane(732, 150, "score 명령 · 탐지율 측정 순서", TEAL, [
    ("seed", "시드 41~60", "새 시드 20개"),
    ("csv", "가짜 데이터 생성", "계정 5개 · 3개월"),
    ("load", "적재", "CSV → MySQL"),
    ("play", "규칙 7개 실행", "validate"),
    ("key", "정답지와 대조", "찾은 수 · 오탐"),
    ("table", "표 출력", "README 수치 출처"),
], 207, TEAL)

# ---------- 3. 로컬 K3s (구현) ----------
lane(902, 150, "로컬 K3s · 모델 서빙과 운영", BLUE, [
    ("sync", "Argo CD", "Git 커밋 → 클러스터 동기화"),
    ("server", "KServe", "통계 모델 · Qwen 0.5B ×2"),
    ("chart", "Prometheus", "지표 · Grafana 대시보드"),
    ("bell", "Alertmanager", "경보 → 웹훅 알림"),
    ("trace", "Tempo", "OpenTelemetry 트레이스"),
], 254, BLUE, arrows=False)
text(1457, 938, "AI 요약의 로컬 LLM과 이상 탐지 모델을 여기서 서빙", "small", SUB, "end")

# ---------- 4. AWS 배포 경로 (CI만 구현) ----------
lane(1072, 150, "AWS 배포 경로", BROWN, [
    ("branch", "GitHub Actions", "테스트 · 비밀키 검사 · 빌드", True),
    ("box", "Docker 이미지", "CI에서 빌드 확인", True),
    ("server", "Amazon EC2", "적재 · 검증 배치"),
    ("icon-rds", "Amazon RDS", "MySQL"),
    ("icon-logs", "Amazon CloudWatch", "로그 · 실패 경보"),
], 254, BROWN, planned=True)
add(f'<rect x="222" y="1088" width="96" height="24" rx="12" fill="#eef1f6"/>')
text(270, 1105, "EC2부터 예정", "micro", SUB, "middle")

# ---------- 범례 ----------
ly = 1250
for i, (label, color, dash) in enumerate([
        ("데이터 흐름 (구현)", BLUE, None), ("예정", GRAY, "6 5"), ("채점 (정답지)", PURPLE, "6 5"),
        ("측정 순서", TEAL, "6 5"), ("배포", BROWN, "6 5")]):
    x = 45 + i * 175
    da = f' stroke-dasharray="{dash}"' if dash else ""
    add(f'<path d="M{x} {ly - 5}H{x + 32}" stroke="{color}" stroke-width="2"{da}/>')
    text(x + 42, ly, label, "micro", SUB)
text(1475, ly, "aws-cloudbill-guard", "micro", SUB, "end")

# ---------- 조립 ----------
markers = "".join(
    f'<marker id="a-{k}" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">'
    f'<path d="M0 0L10 5L0 10z" fill="{c}"/></marker>'
    for k, c in {"b": BLUE, "g": GRAY, "p": PURPLE, "t": TEAL, "o": BROWN}.items())
svg = f'''<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="{W}" height="{H}" viewBox="0 0 {W} {H}" role="img" aria-labelledby="title desc">
<title id="title">CloudBill Guard 아키텍처</title><desc id="desc">가짜 CUR 데이터와 실제 CUR를 같은 적재기로 MySQL에 넣고, SQL 검증 규칙 7개로 정산 오류와 비용 급증을 찾는다. 정답지와 대조해 탐지율을 잰다. AI 요약은 Claude 또는 로컬 K3s의 KServe(Qwen)로 만들고 DB 숫자와 대조한다. K3s에서 Argo CD, Prometheus, Alertmanager, Tempo로 배포와 관측을 한다. CI는 구현, AWS 배포와 알림은 예정.</desc>
<style>text{{font-family:"Apple SD Gothic Neo","Noto Sans CJK KR","Noto Sans KR","Malgun Gothic",sans-serif}} .title{{font-size:36px;font-weight:800}} .section{{font-size:21px;font-weight:760}} .tier{{font-size:17px;font-weight:750}} .label{{font-size:17px;font-weight:740}} .small{{font-size:14px;font-weight:520}} .micro{{font-size:13px;font-weight:650}}</style>
<defs>{markers}
{(HERE / "aws-icons.svgfrag").read_text(encoding="utf-8")}
</defs>
<rect x="0" y="0" width="{W}" height="{H}" fill="#f3f6fb"/>
{chr(10).join(out)}
</svg>
'''
(HERE / "architecture.svg").write_text(svg, encoding="utf-8")
print("wrote", HERE / "architecture.svg")
