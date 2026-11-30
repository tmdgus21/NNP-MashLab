package com.potatomeet.app.data.remote

import com.potatomeet.app.data.remote.dto.CandidatesResponse
import com.potatomeet.app.data.remote.dto.CollectionResponse
import com.potatomeet.app.data.remote.dto.CreateMeetingRequest
import com.potatomeet.app.data.remote.dto.MeetingDto
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingDtoContractTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

    @Test
    fun createMeeting_usesSelectedDatesWithoutRequiredNickname() {
        val encoded =
            json.encodeToString(
                CreateMeetingRequest.serializer(),
                CreateMeetingRequest(
                    title = "모임",
                    selectedDates = listOf("2026-11-20", "2026-11-26"),
                ),
            )
        assertTrue(encoded.contains("\"selectedDates\""))
        assertTrue(!encoded.contains("\"nickname\""))
        assertTrue(!encoded.contains("accounts"))
    }

    @Test
    fun meetingDto_parsesMembersDone() {
        val raw =
            """
            {
              "id":"r1","code":"ABCD2345","title":"t","status":"COLLECTING","revision":1,
              "members":[{"id":"m1","nickname":"감자","role":"OWNER","done":true}],
              "myMemberId":"m1","collectionId":"c1"
            }
            """.trimIndent()
        val dto = json.decodeFromString(MeetingDto.serializer(), raw)
        assertEquals("감자", dto.members.first().nickname)
        assertEquals(true, dto.members.first().done)
        assertEquals("c1", dto.collectionId)
    }

    @Test
    fun collection_parsesSlotCounts() {
        val raw =
            """
            {
              "id":"c1","status":"OPEN",
              "scopeStartsAt":"2026-11-20T00:00:00+09:00",
              "scopeEndsAt":"2026-11-21T00:00:00+09:00",
              "slotCounts":[{"start":"2026-11-20T10:00:00+09:00","end":"2026-11-20T10:30:00+09:00","count":2}],
              "mySubmitted":true,
              "myAvailable":[]
            }
            """.trimIndent()
        val dto = json.decodeFromString(CollectionResponse.serializer(), raw)
        assertEquals(1, dto.slotCounts.size)
        assertEquals(2, dto.slotCounts.first().count)
        assertEquals(true, dto.mySubmitted)
        assertTrue(dto.myAvailable.isEmpty())
    }

    @Test
    fun candidates_keepComparisonAndAllowMissingComparison() {
        val raw =
            """
            {
              "status":"VOTING","revision":2,
              "aiSummary":"1위가 가장 많이 겹칩니다.",
              "aiComparison":[{"sortOrder":1,"pros":["저녁"],"cons":["늦음"]}],
              "votingEndsAt":"2026-12-03T18:00:00+09:00",
              "serverTime":"2026-12-03T15:45:25+09:00",
              "excludedSoonCount":1,
              "candidates":[{
                "id":"c1",
                "startsAt":"2026-12-04T19:00:00+09:00",
                "endsAt":"2026-12-05T01:00:00+09:00",
                "availableCount":3,
                "sortOrder":1,
                "voteCount":2,
                "memberNicknames":["감자"]
              }]
            }
            """.trimIndent()
        val dto = json.decodeFromString(CandidatesResponse.serializer(), raw)
        assertEquals("1위가 가장 많이 겹칩니다.", dto.aiSummary)
        assertEquals(1, dto.aiComparison?.single()?.sortOrder)
        assertEquals(listOf("저녁"), dto.aiComparison?.single()?.pros)
        assertEquals(listOf("늦음"), dto.aiComparison?.single()?.cons)
        assertEquals("2026-12-03T18:00:00+09:00", dto.votingEndsAt)
        assertEquals(1, dto.excludedSoonCount)

        val plain =
            """
            {"status":"VOTING","revision":2,"aiSummary":"문장","aiComparison":null,"candidates":[]}
            """.trimIndent()
        val without = json.decodeFromString(CandidatesResponse.serializer(), plain)
        assertEquals("문장", without.aiSummary)
        assertNull(without.aiComparison)
        assertTrue(without.candidates.isEmpty())
    }
}
