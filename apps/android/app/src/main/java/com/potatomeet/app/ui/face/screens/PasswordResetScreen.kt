package com.potatomeet.app.ui.face.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.potatomeet.app.R

@Composable
fun PasswordResetScreen(
    isLoading: Boolean = false,
    otpPending: Boolean = false,
    passwordStep: Boolean = false,
    serverError: String? = null,
    onRequestOtp: (email: String) -> Unit,
    onVerifyOtp: (code: String) -> Unit,
    onResendOtp: (email: String) -> Unit,
    onConfirm: (password: String, passwordConfirm: String) -> Unit,
    onBackClick: () -> Unit,
) {
    var email by remember { mutableStateOf("") }
    var authCode by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordConfirm by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var confirmVisible by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf("") }
    val errorMessage = localError.ifBlank { serverError.orEmpty() }

    val fieldColors =
        OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = Color.White,
            focusedContainerColor = Color.White,
            unfocusedBorderColor = Color(0xFFE0E0E0),
            focusedBorderColor = Color(0xFFFF9800),
        )

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(horizontal = 30.dp)
                .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "비밀번호 찾기",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF333333),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text =
                when {
                    passwordStep -> "새 비밀번호를 입력해 주세요."
                    otpPending -> "이메일로 받은 인증코드를 입력해 주세요."
                    else -> "가입한 이메일을 입력해 주세요."
                },
            fontSize = 14.sp,
            color = Color(0xFF666666),
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(24.dp))

        if (!otpPending && !passwordStep) {
            OutlinedTextField(
                value = email,
                onValueChange = {
                    email = it
                    localError = ""
                },
                placeholder = { Text("이메일 입력", color = Color(0xFFAAAAAA)) },
                singleLine = true,
                enabled = !isLoading,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(26.dp),
                colors = fieldColors,
            )
        }

        if (otpPending && !passwordStep) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = {
                        if (email.isBlank()) {
                            localError = "이메일을 입력하지 않았습니다."
                        } else {
                            localError = ""
                            onResendOtp(email)
                        }
                    },
                    enabled = !isLoading,
                    modifier = Modifier.weight(1f).height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE8F5E9)),
                    shape = RoundedCornerShape(26.dp),
                ) {
                    Text(
                        text = "재발송",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF2E7D32),
                    )
                }
                OutlinedTextField(
                    value = authCode,
                    onValueChange = {
                        authCode = it.filter { ch -> ch.isDigit() }.take(6)
                        localError = ""
                    },
                    placeholder = { Text("인증코드 입력", color = Color(0xFFAAAAAA)) },
                    singleLine = true,
                    enabled = !isLoading,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1.1f).height(52.dp),
                    shape = RoundedCornerShape(26.dp),
                    colors = fieldColors,
                )
            }
        }

        if (passwordStep) {
            OutlinedTextField(
                value = password,
                onValueChange = {
                    password = it
                    localError = ""
                },
                placeholder = { Text("새 비밀번호 (12자 이상)", color = Color(0xFFAAAAAA)) },
                singleLine = true,
                enabled = !isLoading,
                visualTransformation =
                    if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    Icon(
                        painter =
                            painterResource(
                                if (passwordVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
                            ),
                        contentDescription = if (passwordVisible) "비밀번호 숨기기" else "비밀번호 표시",
                        tint = Color.Gray,
                        modifier =
                            Modifier.size(22.dp).clickable(enabled = !isLoading) {
                                passwordVisible = !passwordVisible
                            },
                    )
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(26.dp),
                colors = fieldColors,
            )
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = passwordConfirm,
                onValueChange = {
                    passwordConfirm = it
                    localError = ""
                },
                placeholder = { Text("새 비밀번호 확인", color = Color(0xFFAAAAAA)) },
                singleLine = true,
                enabled = !isLoading,
                visualTransformation =
                    if (confirmVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    Icon(
                        painter =
                            painterResource(
                                if (confirmVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
                            ),
                        contentDescription = if (confirmVisible) "비밀번호 숨기기" else "비밀번호 표시",
                        tint = Color.Gray,
                        modifier =
                            Modifier.size(22.dp).clickable(enabled = !isLoading) {
                                confirmVisible = !confirmVisible
                            },
                    )
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(26.dp),
                colors = fieldColors,
            )
        }

        if (errorMessage.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = errorMessage,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFD32F2F),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(modifier = Modifier.height(20.dp))
        Button(
            onClick = {
                when {
                    passwordStep && password.isBlank() -> localError = "비밀번호를 입력하지 않았습니다."
                    passwordStep && passwordConfirm.isBlank() -> localError = "비밀번호 확인을 입력하지 않았습니다."
                    passwordStep && password != passwordConfirm -> localError = "비밀번호가 일치하지 않습니다."
                    passwordStep && password.length < 12 -> localError = "비밀번호는 12자 이상이어야 합니다."
                    passwordStep -> {
                        localError = ""
                        onConfirm(password, passwordConfirm)
                    }
                    otpPending && authCode.length != 6 -> localError = "인증코드 6자리를 입력해 주세요."
                    otpPending -> {
                        localError = ""
                        onVerifyOtp(authCode)
                    }
                    email.isBlank() -> localError = "이메일을 입력하지 않았습니다."
                    '@' !in email -> localError = "유효한 이메일을 입력해 주세요."
                    else -> {
                        localError = ""
                        onRequestOtp(email)
                    }
                }
            },
            enabled = !isLoading,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFD54F)),
            shape = RoundedCornerShape(26.dp),
        ) {
            Text(
                text =
                    when {
                        passwordStep -> "비밀번호 변경"
                        otpPending -> "인증하기"
                        else -> "인증코드 보내기"
                    },
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF3C1E1E),
            )
        }

        Spacer(modifier = Modifier.height(16.dp))
        TextButton(onClick = onBackClick, enabled = !isLoading) {
            Text(text = "돌아가기", fontSize = 14.sp, color = Color(0xFF888888))
        }
    }
}
