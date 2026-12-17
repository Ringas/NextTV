package com.nexttv.core.tv
import org.junit.Test
import org.junit.Assert.*
class OverlayGeometryTest {
 @Test fun guideAlwaysLeavesVideoVisible(){for(w in listOf(288f,608f,1106f,1248f,2528f)){val p=browserWidths(w);assertTrue(p.guideTotal<=w*.771f);assertTrue(p.channel>0&&p.programme>0&&p.date>0)}}
 @Test fun tvGuideUsesSeventyPercentWithWiderChannels(){assertEquals(1248f*.70f,browserWidths(1248f).guideTotal,.01f)}
 @Test fun channelHasReadableShareAcrossWindowSizes(){for(w in listOf(608f,960f,1248f,2528f)){val c=browserWidths(w).channel;assertTrue(c>=w*.319f&&c<=w*.351f)}}
 @Test fun logoSlotIsReservedWithoutSqueezingText(){for(w in listOf(288f,608f,960f,1248f,2528f)){val b=browserWidths(w);assertTrue(b.logo>=24f);assertTrue(b.channel>=b.logo+40f)}}
 @Test fun groupHasRoomForAllChannelsLabel(){for(w in listOf(608f,1106f,1248f)){assertTrue(browserWidths(w).group>=140f);assertTrue(browserWidths(w).group<=w*.24f)}}
 @Test fun largerFontGivesGroupsRoomWithoutFillingWindow(){for(w in listOf(608f,928f,1106f)){val normal=browserWidths(w);val large=browserWidths(w,1.3f);assertTrue(large.group>normal.group);assertTrue(large.group>=4*14*1.3f+84);assertTrue(large.group<=w*.30f)}}
 @Test fun bottomPanelAdaptsWithoutGrowingToFullWidth(){assertEquals(.78f,playerPanelFraction(1280f),.001f);assertTrue(playerPanelFraction(640f)>.78f);assertEquals(.82f,playerPanelFraction(320f),.001f)}
 @Test fun groupLabelFitsWithoutNestedPadding(){for(w in listOf(960f,1106f,1248f)){for(fs in listOf(1f,1.3f,1.5f)){val group=browserWidths(w,fs).group;assertTrue("w=$w fs=$fs group=$group",group-24f-20f>=6*16f*fs)}}
 }
 @Test fun dialogHeightGrowsWithFontScaleWithinWindow(){assertEquals(480f,dialogMaxHeightDp(540,1f),.01f);assertTrue(dialogMaxHeightDp(540,1.5f)>480f);assertTrue(dialogMaxHeightDp(540,1.5f)<=540f-48f);assertEquals(120f,dialogMaxHeightDp(120,1f),.01f)}
 @Test fun listLogoSizesAdaptToScreenAndChannelWidth(){
  val tv=listLogoSize(1280f,browserWidths(1248f).channel)
  assertEquals(62.4f,tv.height,.1f);assertEquals(99.84f,tv.width,.1f)
  val small=listLogoSize(960f,browserWidths(928f).channel)
  assertTrue(small.width<tv.width)
  val large=listLogoSize(1920f,browserWidths(1888f).channel)
  assertEquals(75f,large.height,.01f);assertEquals(120f,large.width,.01f)
  val narrow=listLogoSize(608f,browserWidths(576f).channel)
  assertTrue(narrow.width<=browserWidths(576f).channel*.30f+.01f)
 }
 @Test fun infoLogoAdaptsToPanelWidthAndFontScale(){
  val tv=infoLogoSize(1280f*.78f)
  assertEquals(63.9f,tv.height,.1f);assertEquals(105.43f,tv.width,.1f)
  assertEquals(64f,infoLogoSize(1920f*.78f).height,.01f)
  assertTrue(infoLogoSize(1280f*.78f,1.3f).height>tv.height)
 }
}
