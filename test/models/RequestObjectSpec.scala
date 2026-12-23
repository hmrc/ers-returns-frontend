/*
 * Copyright 2026 HM Revenue & Customs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package models

import org.scalatest.PrivateMethodTester
import org.scalatest.matchers.must.Matchers
import org.scalatest.wordspec.AnyWordSpecLike
import org.scalatestplus.play.guice.GuiceOneAppPerSuite
import play.api.i18n.{Lang, Messages, MessagesApi}
import play.api.mvc.AnyContentAsEmpty
import play.api.test.FakeRequest
import utils.DateUtils
import utils.Fixtures.ersRequestObject

import java.time.Instant

class RequestObjectSpec extends AnyWordSpecLike with Matchers with GuiceOneAppPerSuite with PrivateMethodTester {

  def messagesApi: MessagesApi = app.injector.instanceOf[MessagesApi]
  given messages: Messages     = messagesApi.preferred(Seq(Lang.get("en").get))

  val englishMessages: Messages = messagesApi.preferred(Seq(Lang.get("en").get))
  val welshMessages: Messages   = messagesApi.preferred(Seq(Lang.get("cy").get))

  "RequestObject" should {

    Seq("OTHER", "NONTASS", "NON-TASS", "NON_TASS").foreach { scheme =>
      s"return a page title with the correct format for all variations of NON-TASS ($scheme)" in {

        val expected =
          s"Non-TASS - Non-tax advantaged share schemes - ${ersRequestObject.getSchemeReference} - ${DateUtils.getFullTaxYear(ersRequestObject.getTaxYear)}"

        ersRequestObject.copy(schemeType = Some(scheme)).getPageTitle(useV6andV7 = true) mustBe expected
      }

      s"return a page title in Welsh with the correct format for all variations of NON-TASS ($scheme)" in {
        given messages: Messages = messagesApi.preferred(Seq(Lang.get("cy").get))

        val expected =
          s"Dimm-TASS - Cynllun Cynlluniau nad ydyn nhw’n gynlluniau â manteision treth - ${ersRequestObject.getSchemeReference} - ${DateUtils.getFullTaxYear(ersRequestObject.getTaxYear)}"

        ersRequestObject.copy(schemeType = Some(scheme)).getPageTitle(useV6andV7 = true) mustBe expected
      }
    }

    "return a page title with the correct format" in {

      val expected =
        s"${messages(s"ers.scheme.${ersRequestObject.getSchemeType}")} - ${messages(s"ers.scheme.title", "Other")} - ${ersRequestObject.getSchemeReference} - ${DateUtils
            .getFullTaxYear(ersRequestObject.getTaxYear)}"

      ersRequestObject.getPageTitle() mustBe expected
    }

    "return a page title in Welsh with the correct format for scheme Other" in {
      given messages: Messages = messagesApi.preferred(Seq(Lang.get("cy").get))

      val expected =
        s"${messages(s"ers.scheme.${ersRequestObject.getSchemeType}")} - ${messages(s"ers.scheme.title", "Arall")} - ${ersRequestObject.getSchemeReference} - ${DateUtils
            .getFullTaxYear(ersRequestObject.getTaxYear)}"

      ersRequestObject.getPageTitle() mustBe expected
    }

    "return start page title in Welsh with the correct translation for scheme Other" in {
      given messages: Messages = messagesApi.preferred(Seq(Lang.get("cy").get))

      messages("ers_start.page_title", ersRequestObject.getSchemeNameForDisplay) must include("Arall")
    }

    Seq(
      ("CSOP", "1"),
      ("EMI", "2"),
      ("SAYE", "4"),
      ("SIP", "5"),
      ("OTHER", "3"),
      ("NON-TASS", "3")
    ).foreach { (schemeAndSchemeId: (String, String)) =>
      s"return the correct scheme id for ${schemeAndSchemeId._1}" in {
        ersRequestObject.copy(schemeType = Some(schemeAndSchemeId._1)).getSchemeId mustBe schemeAndSchemeId._2
      }
    }

    "return an instance of SchemeInfo with the correct field" in {

      val requestObject       =
        RequestObject(
          None,
          Some("2016/17"),
          Some("AA0000000000000"),
          Some("MyScheme"),
          Some("CSOP"),
          None,
          None,
          None,
          None
        )
      val privateToSchemeInfo = PrivateMethod[SchemeInfo](Symbol("toSchemeInfo"))
      val result              = requestObject invokePrivate privateToSchemeInfo()

      result.schemeName mustBe "MyScheme"
      result.schemeId   mustBe "1"
      result.schemeType mustBe "CSOP"
      result.schemeRef  mustBe "AA0000000000000"
      result.taxYear    mustBe "2016/17"
    }

    "return an instance of ErsMetaData with the correct field" in {

      given request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest("GET", "/foo")

      val requestObject =
        RequestObject(
          None,
          Some("2016/17"),
          Some("AA0000000000000"),
          Some("MyScheme"),
          Some("CSOP"),
          None,
          Some("empRef"),
          None,
          None
        )

      val expectedSchemeInfo =
        SchemeInfo(
          "AA0000000000000",
          null, // absolute DateTime comparison is brittle, tolerance checked below
          "1",
          "2016/17",
          "MyScheme",
          "CSOP"
        )

      val result             = requestObject.toErsMetaData
      val resultTimestamp    = result.schemeInfo.timestamp
      val adjustedSchemeInfo = result.schemeInfo.copy(timestamp = null)
      val diff: Int          = resultTimestamp.compareTo(Instant.now)

      diff                 must be < 100
      adjustedSchemeInfo mustBe expectedSchemeInfo
      result.ipRef       mustBe request.remoteAddress
      result.aoRef       mustBe None
      result.empRef      mustBe "empRef"
      result.agentRef    mustBe None
      result.sapNumber   mustBe None
    }
  }

  "RequestObject.startsWithVowel" should {
    "return true if the scheme starts with a vowel" in {
      RequestObject.startsWithVowel("EMI")   mustBe true
      RequestObject.startsWithVowel("OTHER") mustBe true
    }

    "return false is the scheme starts with a consonant" in {
      RequestObject.startsWithVowel("CSOP") mustBe false
      RequestObject.startsWithVowel("SIP")  mustBe false
    }

    "return false is the scheme is empty" in {
      RequestObject.startsWithVowel("") mustBe false
    }
  }

  "RequestObject.getSchemeHeadingName" should {

    val otherSchemeWithHeading = ("OTHER", "Other schemes and arrangements")

    val schemesWithHeadings = Seq(
      ("CSOP", "Company Share Option Plan"),
      ("SAYE", "Save As You Earn"),
      ("EMI", "Enterprise Management Incentives"),
      ("SIP", "Share Incentive Plan")
    )

    val nonTassAndAliasesSchemesWithHeadings =
      Seq(
        ("OTHER", "non-tax advantaged share"),
        ("NONTASS", "non-tax advantaged share"),
        ("NON-TASS", "non-tax advantaged share"),
        ("NON_TASS", "non-tax advantaged share")
      )

    (schemesWithHeadings :+ otherSchemeWithHeading).foreach { (schemeWithHeading: (String, String)) =>
      s"return the correct scheme heading name when passed ${schemeWithHeading._1} with useV6andV7 set to false" in {
        ersRequestObject
          .copy(schemeType = Some(schemeWithHeading._1))
          .getSchemeHeadingName() mustBe schemeWithHeading._2
      }
    }

    (schemesWithHeadings ++ nonTassAndAliasesSchemesWithHeadings).foreach { (schemeWithHeading: (String, String)) =>
      s"return the correct scheme heading name when passed ${schemeWithHeading._1} with useV6andV7 set to true" in {
        ersRequestObject.copy(schemeType = Some(schemeWithHeading._1)).getSchemeHeadingName(true) mustBe
          schemeWithHeading._2
      }
    }
  }

  "RequestObject.getSchemeWithArticle" should {
    "prepend 'an' for schemes beginning with vowel when lang code is 'en'" in {
      given messages: Messages = englishMessages
      val result               = RequestObject.getSchemeWithArticle("EMI")
      result mustBe "an EMI"
    }

    "prepend 'a' for schemes beginning with consonant when lang code is 'en'" in {
      given messages: Messages = englishMessages
      val result               = RequestObject.getSchemeWithArticle("CSOP")
      result mustBe "a CSOP"
    }

    "return 'ARALL' for scheme = 'OTHER' when lang code is 'cy'" in {
      given messages: Messages = welshMessages
      val result               = RequestObject.getSchemeWithArticle("OTHER")
      result mustBe "ARALL"
    }

    "default to 'a <scheme>' for unknown lang codes" in {
      val frenchMessages: Messages = messagesApi.preferred(Seq(Lang.get("fr").get))
      given messages: Messages     = frenchMessages
      val result                   = RequestObject.getSchemeWithArticle("CSOP")
      result mustBe "a CSOP"
    }

    "return non-tax advantaged share when passed non-tax advantaged share" in {
      given messages: Messages = englishMessages

      val result = RequestObject.getSchemeWithArticle("non-tax advantaged share")
      result mustBe "a non-tax advantaged share"
    }
  }

}
