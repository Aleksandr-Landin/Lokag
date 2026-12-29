package com.alexandr.iskrinka.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun AboutScreen(onBack: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0F0F1E)) // Тёмный фон
    ) {
        // 1. Шапка с градиентом
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color(0xFF4A148C), Color(0xFF01579B))
                    )
                )
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "←",
                fontSize = 24.sp,
                color = Color(0xFFE0E0E0),
                modifier = Modifier
                    .padding(end = 16.dp)
                    .clickable { onBack() } // Возврат назад
            )
            Text(
                text = "⚙️ О приложении",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFE0E0E0)
            )
        }

        // 2. Карточка по центру
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF1E1E2E)) // Цвет карточки
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(text = "💫", fontSize = 80.sp)
                
                // Градиентный текст названия
                Text(
                    text = "ИСКрИНКА",
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    style = androidx.compose.ui.text.TextStyle(
                        brush = Brush.horizontalGradient(
                            colors = listOf(Color(0xFFB39DDB), Color(0xFF4FC3F7))
                        )
                    ),
                    textAlign = TextAlign.Center
                )
                
                Spacer(modifier = Modifier.height(8.dp))
                
                Text(
                    text = "v1.0-beta",
                    fontSize = 14.sp,
                    color = Color(0xFF757575)
                )
                
                Spacer(modifier = Modifier.height(24.dp))
                
                // Декоративная линия
                Box(
                    modifier = Modifier
                        .width(60.dp)
                        .height(2.dp)
                        .background(
                            brush = Brush.horizontalGradient(
                                colors = listOf(Color(0xFF4A148C), Color(0xFF01579B))
                            )
                        )
                )
                
                Spacer(modifier = Modifier.height(24.dp))
                
                Text(
                    text = "Локальный ИИ-ассистент\nс памятью и базой знаний",
                    fontSize = 16.sp,
                    color = Color(0xFFE0E0E0),
                    textAlign = TextAlign.Center,
                    lineHeight = 24.sp
                )
                
                Spacer(modifier = Modifier.height(32.dp))
                
                Text(
                    text = "Создано с душой\nи упорством",
                    fontSize = 15.sp,
                    color = Color(0xFFB39DDB),
                    fontStyle = FontStyle.Italic,
                    textAlign = TextAlign.Center
                )
                
                Spacer(modifier = Modifier.height(32.dp))
                
                Text(
                    text = "© 2026",
                    fontSize = 12.sp,
                    color = Color(0xFF757575)
                )
            }
        }
    }
}
