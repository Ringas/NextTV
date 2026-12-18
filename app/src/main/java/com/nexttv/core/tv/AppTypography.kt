@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)
package com.nexttv.core.tv

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.nexttv.R
import kotlin.math.roundToInt

/** 小米 MiSans 子集：只打包应用真正用到的字形，两个字重共约 390KB，压缩后约 270KB。 */
internal val MiSansFamily=FontFamily(
 androidx.compose.ui.text.font.Font(R.font.misans_regular,FontWeight.Normal),
 androidx.compose.ui.text.font.Font(R.font.misans_semibold,FontWeight.Medium),
 androidx.compose.ui.text.font.Font(R.font.misans_semibold,FontWeight.SemiBold),
 androidx.compose.ui.text.font.Font(R.font.misans_semibold,FontWeight.Bold),
 androidx.compose.ui.text.font.Font(R.font.misans_semibold,FontWeight.Black),
)

internal val LocalAppForeground=androidx.compose.runtime.staticCompositionLocalOf{NextTvStyle.Text}
/** 系统字号倍率(不含界面字号:该档已折进 density,布局与文字自动同步)。 */
internal val LocalBaseFontScale=androidx.compose.runtime.staticCompositionLocalOf{1f}

@Composable internal fun AppText(text:String,modifier:Modifier=Modifier,color:Color=Color.Unspecified,fontSize:TextUnit=InteractionStyle.body,fontWeight:FontWeight?=null,maxLines:Int=Int.MAX_VALUE,overflow:TextOverflow=TextOverflow.Ellipsis,textAlign:TextAlign?=null,shadow:androidx.compose.ui.graphics.Shadow?=null,fontFeatureSettings:String?=null,lineHeight:TextUnit?=null,letterSpacing:TextUnit=TextUnit.Unspecified){
 val base=if(shadow==null)androidx.tv.material3.LocalTextStyle.current else androidx.tv.material3.LocalTextStyle.current.copy(shadow=shadow)
 androidx.tv.material3.Text(text,modifier,style=if(fontFeatureSettings==null)base else base.copy(fontFeatureSettings=fontFeatureSettings),color=if(color==Color.Unspecified)LocalAppForeground.current else color,fontSize=fontSize,fontWeight=fontWeight,fontFamily=MiSansFamily,lineHeight=lineHeight?:fontSize*1.3f,maxLines=maxLines,overflow=overflow,textAlign=textAlign,letterSpacing=letterSpacing)
}

/**
 * Honor the system font scale and the viewport reference without scaling layout dp.
 * 界面字号(uiTextScale)折进 density:sp 与 dp 同步缩放,固定尺寸容器也随之适配;
 * fontScale 只保留系统字号与排版视口,散落的随动乘法(InteractionStyle.uiScale)读到的
 * 是不含界面字号的倍率,和 density 里的界面字号相乘后与历史行为逐像素一致。
 */
@Composable internal fun AppTextScale(content:@Composable ()->Unit){
 val current=androidx.compose.ui.platform.LocalDensity.current
 val viewport=tvTypographyScale(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp)
 // 用户选择的界面字号：同时作用于文字与布局，与设置页"布局随之适配"的承诺一致。
 val userScale=com.nexttv.core.App.get().prefs.uiTextScale/100f
 val enlarged=androidx.compose.runtime.remember(current,viewport,userScale){Density(current.density*userScale,current.fontScale*viewport)}
 androidx.compose.runtime.CompositionLocalProvider(
  androidx.compose.ui.platform.LocalDensity provides enlarged,
  LocalBaseFontScale provides current.fontScale,
  content=content,
 )
}

/**
 * Keep the current oversized type/layout treatment for explicitly selected areas
 * (the three home tabs and Settings). Nested inside [AppTextScale], this restores
 * the pre-Alpha.53 viewport density without changing the global font ramp.
 */
@Composable internal fun CurrentViewportScale(content:@Composable ()->Unit){
 val baseDensity=androidx.compose.ui.platform.LocalDensity.current
 val baseConfig=androidx.compose.ui.platform.LocalConfiguration.current
 val baseFontScale=LocalBaseFontScale.current
 val viewport=tvViewportScale(baseConfig.screenHeightDp)
 val scaledDensity=androidx.compose.runtime.remember(baseDensity,baseFontScale,viewport){Density(baseDensity.density*viewport,baseFontScale)}
 val scaledConfig=androidx.compose.runtime.remember(baseConfig,viewport){
  android.content.res.Configuration(baseConfig).apply {
   screenWidthDp=(baseConfig.screenWidthDp/viewport).roundToInt().coerceAtLeast(1)
   screenHeightDp=(baseConfig.screenHeightDp/viewport).roundToInt().coerceAtLeast(1)
   if (smallestScreenWidthDp>0) smallestScreenWidthDp=(smallestScreenWidthDp/viewport).roundToInt().coerceAtLeast(1)
   densityDpi=(baseConfig.densityDpi*viewport).roundToInt()
  }
 }
 androidx.compose.runtime.CompositionLocalProvider(
  androidx.compose.ui.platform.LocalDensity provides scaledDensity,
  androidx.compose.ui.platform.LocalConfiguration provides scaledConfig,
  content=content,
 )
}

/** Keep at least the requested enlarged size; compensate unusually wide logical TV canvases. */
internal fun tvTypographyScale(widthDp:Int):Float=(widthDp*29f/(1920f*16f)).coerceIn(1f,1.8f)

/**
 * The design ramp is authored for a 960×540 dp TV canvas (1080p at xhdpi).
 * Explicit current-scale areas use panel height so they keep their larger physical
 * treatment on 1080p and 4K, while the global ramp above stays Alpha.50-compatible.
 */
internal fun tvViewportScale(heightDp:Int):Float=(heightDp/540f).coerceIn(1f,4f)
