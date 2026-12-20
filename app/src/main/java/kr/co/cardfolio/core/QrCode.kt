package kr.co.cardfolio.core

import com.google.zxing.common.BitMatrix
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

fun qrMatrix(fields: CardFields, size: Int): BitMatrix = QRCodeWriter().encode(
    VCard.encode(fields), BarcodeFormat.QR_CODE, size, size,
    mapOf(
        EncodeHintType.CHARACTER_SET to "UTF-8",
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to 4
    )
)
