package kr.co.cardfolio.core

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.client.result.AddressBookParsedResult
import com.google.zxing.client.result.ResultParser
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.*
import org.junit.Test

class QrRoundTripTest {
    @Test fun scannerReadsKoreanContactWithoutThePrivateMemo() {
        val fields = CardFields(
            name = "윤서연", company = "빛나 디자인", department = "기획팀", title = "이사",
            phone1 = "010-1234-5678", phone2 = "02-123-4567", phone3 = "070-9887-6543",
            email = "studio@example.org", address = "서울특별시 강남구 테헤란로 1, 901호 (명함 비즈니스센터 서관 디자인스튜디오)",
            memo = "공개 금지"
        )
        val grid = qrMatrix(fields, 960)
        val pixels = IntArray(grid.width * grid.height) { i ->
            if (grid[i % grid.width, i / grid.width]) 0xff000000.toInt() else -1
        }
        val source = RGBLuminanceSource(grid.width, grid.height, pixels)
        val result = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)))
        assertFalse(result.text.contains(fields.memo))
        val contact = ResultParser.parseResult(result) as AddressBookParsedResult
        assertEquals(fields.name, contact.names.first())
        assertEquals(fields.email, contact.emails.first())
        assertEquals(fields.phone3, contact.phoneNumbers.last())
        assertTrue(contact.org.contains(fields.company))
        assertTrue(contact.addresses.first().contains(fields.address))
    }
}
