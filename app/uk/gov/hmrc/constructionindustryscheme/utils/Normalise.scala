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

package uk.gov.hmrc.constructionindustryscheme.utils

object Normalise {

  def nonBlank(value: Option[String]): Option[String] =
    value.map(_.trim).filter(_.nonEmpty)

  def isBlank(value: Option[String]): Boolean =
    nonBlank(value).isEmpty

  def isYes(s: String): Boolean =
    s != null && s.trim.equalsIgnoreCase("yes")

  // NINOtype is exactly 9 uppercase characters with the final suffix letter A-D or a space
  def normaliseNino(nino: String): String = {
    val compact = nino.replaceAll("\\s", "").toUpperCase
    if (compact.length == 8) compact + " " else compact
  }

  def normaliseCompact(value: String): String =
    value.replaceAll("\\s", "").toUpperCase

  // Tax office numbers are 3 digits. The known-facts source holds them as NUMBER(3,0), so 064 arrives as "64".
  // Left-pad all-digit values shorter than 3 so the leading zero is kept; anything else is returned unchanged.
  def padTaxOfficeNumber(value: String): String =
    if (value != null && value.nonEmpty && value.length < 3 && value.forall(_.isDigit))
      value.reverse.padTo(3, '0').reverse
    else value
}
