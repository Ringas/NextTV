package com.nexttv.core.tv

internal data class BrowserWidths(val group:Float,val channel:Float,val programme:Float,val date:Float,val logo:Float) {
    val guideTotal get()=channel+programme+date
}
/** Values are dp, derived from the actual available window rather than physical TV inches. */
internal fun browserWidths(width:Float,fontScale:Float=1f):BrowserWidths {
    val compact=((960f-width)/480f).coerceIn(0f,1f)
    val channel=width*(.32f+.03f*compact)
    val logo=(channel*.18f).coerceIn(30f,68f).coerceAtMost(channel*.4f)
    val group=(width*(.115f+.065f*compact)).coerceAtLeast(minOf(144f*fontScale.coerceAtLeast(1f),width*.30f))
    return BrowserWidths(group,channel,
        width*(.30f+.01f*compact),width*(.08f+.03f*compact),logo)
}
internal fun playerPanelFraction(width:Float):Float = .78f+.04f*((960f-width)/480f).coerceIn(0f,1f)

internal data class ListLogoSize(val width:Float,val height:Float)
internal data class InfoLogoSize(val width:Float,val height:Float)

/** 两处列表台标共用尺寸：随屏幕宽度与字号缩放，并受频道列宽度约束。 */
internal fun listLogoSize(screenWidthDp:Float,channelWidthDp:Float,fontScale:Float=1f):ListLogoSize {
    val ui=fontScale.coerceIn(1f,1.3f)
    val desired=(screenWidthDp*.08625f).coerceIn(70f,120f)*ui
    // 行内频道名占约 2/3、台标最多占 1/3（扣除行内边距与间距后约为频道列的 28%）。
    val width=if(channelWidthDp>0f)minOf(desired,channelWidthDp*.25f) else desired
    // 常见台标接近 16:9；按宽度推导 1.6:1 的容器，避免竖向留白撑高列表行。
    return ListLogoSize(width,width/1.6f)
}

internal fun listLogoSizeForScreen(screenWidthDp:Float,fontScale:Float=1f):ListLogoSize {
    val available=(screenWidthDp-32f).coerceAtLeast(0f)
    return listLogoSize(screenWidthDp,browserWidths(available,fontScale).channel,fontScale)
}

/** 播放信息栏台标尺寸：随信息栏面板宽度与字号缩放。 */
internal fun infoLogoSize(panelWidthDp:Float,fontScale:Float=1f):InfoLogoSize {
    val ui=fontScale.coerceIn(1f,1.3f)
    // 高度不超过信息行原高 64dp，避免台标溢出把信息区与分隔线的间距撑大。
    val height=(panelWidthDp*.064f).coerceIn(48f,64f)*ui
    return InfoLogoSize(height*1.65f,height)
}

/** Dialog ceiling: grows with the system font scale while staying inside the window. */
internal fun dialogMaxHeightDp(screenHeightDp:Int,fontScale:Float=1f):Float =
    (screenHeightDp-48f).coerceIn(120f,480f*fontScale.coerceAtLeast(1f))

internal data class HomeSafeInsets(val horizontal:Float,val vertical:Float)
/** Reference tvOS 1920×1080 safe region, expressed as ratios of the Android logical window. */
internal fun homeSafeInsets(width:Int,height:Int)=HomeSafeInsets((width/24f).coerceIn(16f,80f),(height/18f).coerceIn(12f,60f))
