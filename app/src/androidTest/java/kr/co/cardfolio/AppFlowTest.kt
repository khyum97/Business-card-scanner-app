package kr.co.cardfolio

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.core.content.FileProvider
import androidx.compose.ui.geometry.Offset
import java.io.File
import androidx.test.ext.junit.runners.AndroidJUnit4
import kr.co.cardfolio.core.SaveTarget
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun waitText(value: String) {
        ui.waitUntil(20_000) { ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun type(label: String, value: String) {
        ui.onNodeWithTag("field-$label").performScrollTo().performTextReplacement(value)
    }

    private fun isolatedModel(): CardModel {
        assumeTrue(Build.MODEL.contains("sdk_gphone") || Build.FINGERPRINT.contains("emulator") ||
            Build.HARDWARE == "ranchu")
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[CardModel::class.java] }
        ui.waitUntil(20_000) { !model.loading }
        assumeTrue(model.cards.isEmpty() && model.ownCard == null && model.defaultTarget == SaveTarget.Book)
        return model
    }

    @Test fun manualEntryEditSearchDuplicateWarningFavoriteAndRemoval() {
        val model = isolatedModel()
        ui.onNodeWithText("직접 입력").performScrollTo().performClick()
        ui.onNodeWithText("명함 저장").performClick()
        ui.onNodeWithText("한 가지를 입력", substring = true).assertExists()
        type("이름", "정하늘")
        type("회사명", "새봄연구소")
        type("전화번호 1", "010-0000-9173")
        type("전화번호 2", "02-000-9174")
        type("메모", "전시회")
        ui.onNodeWithText("명함 저장").performClick()
        waitText("명함 상세")
        ui.onNodeWithText("정하늘").assertExists()
        ui.onNodeWithText("문자").performScrollTo().performClick()
        waitText("문자 보낼 번호")
        ui.onNodeWithText("취소").performClick()
        ui.onNodeWithContentDescription("즐겨찾기 추가").performClick()
        ui.waitUntil(8000) { model.selected?.favorite == true }
        ui.onNodeWithText("수정").performClick()
        type("이름", "정하늘님")
        ui.onNodeWithText("명함 저장").performClick()
        waitText("명함 상세")
        ui.onNodeWithContentDescription("뒤로").performClick()
        waitText("명함 추가")
        ui.onNode(hasSetTextAction()).performTextInput("00009173")
        ui.onNodeWithText("정하늘님").assertExists()
        ui.onNodeWithContentDescription("검색어 지우기").performClick()
        ui.onNodeWithText("명함 추가").performClick()
        ui.onNodeWithText("직접 입력").performClick()
        type("전화번호 2", "+82 10 0000 9173")
        ui.onNodeWithText("명함 저장").performClick()
        waitText("이미 저장한 번호나 이메일이에요")
        ui.onNodeWithText("취소").performClick()
        ui.onNodeWithContentDescription("뒤로").performClick()
        ui.onNodeWithText("나가기").performClick()
        ui.onNodeWithText("정하늘님").performClick()
        ui.onNodeWithText("명함 삭제").performScrollTo().performClick()
        ui.onNodeWithText("삭제").performClick()
        waitText("첫 명함을 담아보세요")
        assertTrue(model.cards.isEmpty())
    }

    @Test fun imageUriThroughCornerAdjustmentOcrAndLocalSave() {
        val model = isolatedModel()
        val context = ui.activity
        val image = File(context.cacheDir, "camera/card-example.jpg")
        ScannerTest().writeExample(image)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", image)
        ui.runOnIdle { model.loadPhoto(uri, false) }
        waitText("모서리 보정")
        assertNotNull(model.autoCorners)
        val old = model.corners[0]
        ui.onNodeWithContentDescription("명함 영역 조절").performTouchInput {
            val contentWidth = width - 42 * density
            val contentHeight = contentWidth * (1380f / 1930f)
            val start = Offset(21 * density + old.x * contentWidth, (height - contentHeight) / 2 + old.y * contentHeight)
            swipe(start, start + Offset(65f, 20f), 500)
        }
        ui.waitUntil(5000) { model.corners[0] != old }
        ui.onNodeWithText("자동").performClick()
        ui.onNodeWithText("90 × 50 비율").performClick()
        ui.onNodeWithText("보정하고 글자 읽기").performClick()
        waitText("인식 결과 확인")
        assertEquals("김서윤", model.draft.fields.name)
        assertEquals("01012345678", model.draft.fields.phone1.filter(Char::isDigit))
        assertEquals("hello@example.org", model.draft.fields.email)
        assertTrue((model.corrected?.width ?: 0) > (model.corrected?.height ?: 0))
        ui.onNodeWithContentDescription("이름 지우기").performScrollTo().performClick()
        ui.waitUntil(5000) { model.draft.fields.name.isEmpty() }
        ui.onNodeWithContentDescription("이름 자동 채우기").performScrollTo().performClick()
        waitText("김서윤")
        ui.onAllNodesWithText("김서윤").onLast().performClick()
        ui.waitUntil(5000) { model.draft.fields.name == "김서윤" }
        type("전화번호 2", "010 5555 6666")
        type("메모", "박람회에서 만남")
        ui.onNodeWithText("명함 저장").performClick()
        waitText("명함 상세")
        assertEquals("010-5555-6666", model.selected?.fields?.phone2)
        assertNotNull(model.selected?.image)
        ui.onNodeWithContentDescription("명함 사진 확대").performScrollTo().performClick()
        ui.onNodeWithContentDescription("닫기").performClick()
        // Add back-side photo from DetailPage, crop, orient, save, verify switcher and remove back.
        val backUri = FileProvider.getUriForFile(context, "${context.packageName}.files", image)
        ui.runOnIdle { model.loadBackPhoto(backUri, model.selected) }
        waitText("뒷면 모서리 보정")
        ui.onNodeWithText("보정하고 뒷면 저장").performClick()
        waitText("명함 상세")
        ui.waitUntil(8000) { model.selected?.backImage != null }
        waitText("뒷면")
        ui.onNodeWithText("앞면").assertExists()
        ui.onNodeWithContentDescription("명함 뒷면 사진 확대").assertExists()
        ui.onNodeWithText("뒷면 삭제").performScrollTo().performClick()
        waitText("삭제")
        ui.onNodeWithText("삭제").performClick()
        ui.waitUntil(8000) { model.selected?.backImage == null }
        ui.onNodeWithText("명함 삭제").performScrollTo().performClick()
        waitText("삭제")
        ui.onNodeWithText("삭제").performClick()
        waitText("첫 명함을 담아보세요")
    }

    @Test fun ownQrPersistsThroughRecreationAndDefaultSelectionIsIndependent() {
        val model = isolatedModel()
        ui.onNodeWithText("내 명함").performClick()
        ui.onNodeWithText("직접 입력").performScrollTo().performClick()
        type("이름", "이도윤")
        type("이메일", "doyun@example.org")
        type("전화번호 1", "010-0000-5150")
        ui.onNodeWithText("저장하고 QR 보기").performClick()
        waitText("크게 보기")
        ui.onNodeWithText("크게 보기").performScrollTo().performClick()
        ui.onNodeWithContentDescription("연락처 저장 QR").assertIsDisplayed()
        ui.onNodeWithText("닫기").performClick()
        ui.activityRule.scenario.recreate()
        waitText("QR 이미지 공유")
        assertTrue(model.cards.isEmpty())
        ui.onNodeWithText("설정").performClick()
        ui.onNodeWithText("기본 저장 위치").performClick()
        ui.onNodeWithText("연락처 앱에서 선택").performClick()
        ui.waitUntil(8000) { model.defaultTarget == SaveTarget.Editor }
        ui.onNodeWithText("기본 저장 위치").performClick()
        ui.onNodeWithText("명함첩에만 저장").performClick()
        ui.waitUntil(8000) { model.defaultTarget == SaveTarget.Book }
        ui.onNodeWithText("내 명함").performClick()
        ui.onNodeWithText("내 명함 삭제").performScrollTo().performClick()
        waitText("삭제")
        ui.onNodeWithText("삭제").performClick()
        waitText("내 명함을 QR로 건네세요")
    }
}
