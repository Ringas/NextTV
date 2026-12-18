// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

/** One TV Material theme now owns the palette; no Material3 view layer remains. */
@Composable internal fun NextTvTheme(content:@Composable ()->Unit){
 val light=com.nexttv.core.App.get().prefs.lightTheme
 val tv=if(light)androidx.tv.material3.lightColorScheme()else androidx.tv.material3.darkColorScheme()
 // MiSans 在主题层兜底：任何直接使用 tv.material3.Text 的文本也走应用字体。
 androidx.compose.runtime.CompositionLocalProvider(
  LocalAppForeground provides NextTvStyle.Text,
  androidx.tv.material3.LocalTextStyle provides androidx.tv.material3.LocalTextStyle.current.copy(fontFamily=MiSansFamily)){
  androidx.tv.material3.MaterialTheme(
   colorScheme=tv.copy(background=NextTvStyle.Background,onBackground=NextTvStyle.Text,
    surface=NextTvStyle.Surface,onSurface=NextTvStyle.Text,primary=NextTvStyle.Accent,
    onPrimary=NextTvStyle.Background),
   content=content)
 }
}
