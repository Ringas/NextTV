package com.nexttv
import com.nexttv.core.tv.playbackIdentityFacts
import com.nexttv.core.tv.routeBadge
import org.junit.Assert.*
import org.junit.Test
class PlaybackIdentityTest{
 @Test fun fourOrderedFields(){assertEquals(listOf("1/2","1080P","立体声","0 B/s"),playbackIdentityFacts(2,0,1080,2,0))}
 @Test fun singleRouteStillVisible(){assertEquals("1/1",playbackIdentityFacts(1,0,720,1,1024).first())}
 @Test fun unknownNotInvented(){assertEquals(listOf("—","—","—","—"),playbackIdentityFacts(0,-1,0,0,null))}
 @Test fun routeBadgeAlwaysTellsHowManyRoutesAndWhichOne(){assertEquals(listOf("1/2","1080P","立体声","0 B/s"),playbackIdentityFacts(2,-1,1080,2,0))}
 @Test fun routeBadgeSurvivesARouteThatNeverRendered(){assertEquals(listOf("2/3","—","—","—"),playbackIdentityFacts(3,1,0,0,null))}
 @Test fun noRouteAtAllIsTheOnlyDash(){assertEquals("—",routeBadge(0,0))}
 @Test fun settledRouteShowsTheConcreteIndex(){assertEquals("2/2",routeBadge(2,1))}
 @Test fun badgeClampsOutOfRangeIndex(){assertEquals("1/1",routeBadge(1,7))}
 @Test fun ultraResolutionAndAudio(){assertEquals(listOf("2/2","4K","5.1","1.5 MB/s"),playbackIdentityFacts(2,1,2160,6,1572864))}
 @Test fun eightK(){assertEquals("8K",playbackIdentityFacts(1,0,4320,2,1)[1])}
}
