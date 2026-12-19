package com.nexttv.core.tv
import org.junit.Assert.*
import org.junit.Test
class PlaybackFactsTest {
 @Test fun identityRowKeepsOneOwnerPerFact(){val facts=playbackIdentityFacts(2,1,1080,2,2097152);assertEquals(listOf("2/2","1080P","立体声","2.0 MB/s"),facts);assertEquals(facts.size,facts.toSet().size)}
 @Test fun unknownValuesKeepTheirOwnDash(){assertEquals(listOf("1/1","—","—","—"),playbackIdentityFacts(1,0,0,0,null))}
 @Test fun fourKAndZeroDownloadRemainHonest(){assertEquals(listOf("1/1","4K","5.1","0 B/s"),playbackIdentityFacts(1,0,2160,6,0))}
 @Test fun eightKAndOtherResolutionsKeepUnits(){assertTrue(playbackIdentityFacts(1,0,4320,0,null).contains("8K"));assertTrue(playbackIdentityFacts(1,0,720,0,null).contains("720P"))}
 @Test fun zeroRoutesGetDashBadge(){assertEquals("—",routeBadge(0,0));assertEquals("1/1",routeBadge(1,0))}
}