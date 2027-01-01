package com.music.bitchord.ui.screens

/**
 * KO: whether what is typed into the Settings search answers to a row's words.
 *
 * Settings were renamed so both Griffin apps call a thing by one name; someone who learnt
 * the old one still types it. An old name therefore looks for the new one as well, on every
 * row at once, rather than being kept beside each row it used to name.
 */
internal object SettingsWords {
    /** Names that are gone from the screens → what to look for instead. */
    private val renamed: List<Pair<List<String>, List<String>>> = listOf(
        listOf("파티", "파티 코드", "호스트") to listOf("함께 듣기"),
        listOf("라이브러리") to listOf("보관함"),
        listOf("대기열", "다음 재생") to listOf("다음 곡 목록"),
        listOf("가사 오프셋", "가사 싱크 조절") to listOf("가사 시간 맞추기"),
        listOf("수면 타이머") to listOf("취침 타이머"),
        listOf("가사 제공처", "제공처") to listOf("가사 소스"),
        listOf("내장 무손실 음원", "내장 무손실 소스") to listOf("음원 소스"),
        listOf("품질 향상") to listOf("음질 업그레이드"),
        listOf("비디오로 변환", "동영상으로 변환") to listOf("동영상으로 전환"),
        listOf("움직이는 앨범 아트", "움직이는 커버 아트", "앨범 아트", "아트워크", "커버 아트") to listOf("커버"),
        listOf("아티스트 서명", "서명") to listOf("아티스트 사인"),
        listOf("해설") to listOf("노래 해석"),
        listOf("따라 부르기", "보컬 줄이기", "노래방 모드") to listOf("노래방"),
        listOf("PC에 연결") to listOf("PC 연결"),
        listOf("플레이리스트") to listOf("재생목록"),
        listOf("오디오 품질", "품질") to listOf("음질"),
        listOf("비디오") to listOf("동영상"),
        listOf("장치", "디바이스") to listOf("기기"),
        listOf("트랙") to listOf("곡"),
        listOf("즐겨찾기") to listOf("좋아요"),
        listOf("재시도") to listOf("다시 시도"),
        listOf("최근 재생") to listOf("재생 기록"),
        listOf("음량 정규화", "음량 평준화") to listOf("음량 고르게"),
        listOf("음량 막대") to listOf("볼륨 막대"),
        listOf("가사에 AI 사용", "AI 가사 번역") to listOf("AI 번역"),
        listOf("티어", "무료 티어") to listOf("무료 등급"),
        listOf("월간", "예산", "월 사용 한도") to listOf("월 한도"),
        listOf("외국어 곡 자동 번역") to listOf("가사 자동 번역"),
        listOf("새로 바뀐 점", "새로워진 점", "새로운 기능") to listOf("새 기능"),
        listOf("화면 및 모양") to listOf("화면과 모양"),
        listOf("스크로블") to listOf("기록 보내기"),
        listOf("음절", "음절 단위 가사") to listOf("글자마다"),
        listOf("소스에서 직접 스트리밍", "소스 직접 스트리밍") to listOf("처음부터 고음질"),
    )

    fun matches(query: String, keywords: List<String?>): Boolean {
        val needle = query.trim()
        if (needle.isEmpty()) return true
        return lookedFor(needle).any { word -> keywords.any { it?.contains(word, ignoreCase = true) == true } }
    }

    /** [needle], and the new name of whatever old one it is or begins. A letter alone names nothing. */
    private fun lookedFor(needle: String): List<String> =
        if (needle.length < 2) listOf(needle)
        else listOf(needle) + renamed.filter { (old, _) -> old.any { it.startsWith(needle, ignoreCase = true) } }.flatMap { it.second }
}
