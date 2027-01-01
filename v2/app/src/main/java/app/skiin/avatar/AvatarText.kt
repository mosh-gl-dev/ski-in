package app.skiin.avatar

import app.skiin.R
import app.skiin.core.avatar.Age
import app.skiin.core.avatar.Choice
import app.skiin.core.avatar.Gloves
import app.skiin.core.avatar.Helmet
import app.skiin.core.avatar.Jacket
import app.skiin.core.avatar.Lens
import app.skiin.core.avatar.Pants
import app.skiin.core.avatar.Skin
import app.skiin.core.avatar.Skis
import app.skiin.core.avatar.Who

/** The Hebrew name of every choice of "הדמות שלי" (spec 05's lists), as a string resource. */
object AvatarText {
    fun of(c: Choice): Int = when (c) {
        is Who -> when (c) { Who.Man -> R.string.av_who_man; Who.Woman -> R.string.av_who_woman }
        is Age -> when (c) { Age.Adult -> R.string.av_age_adult; Age.Teen -> R.string.av_age_teen; Age.Child -> R.string.av_age_child }
        is Skin -> when (c) {
            Skin.VeryLight -> R.string.av_skin_very_light
            Skin.Light -> R.string.av_skin_light
            Skin.Wheat -> R.string.av_skin_wheat
            Skin.Tan -> R.string.av_skin_tan
            Skin.Brown -> R.string.av_skin_brown
            Skin.Dark -> R.string.av_skin_dark
        }
        is Helmet -> when (c) {
            Helmet.White -> R.string.av_c_white
            Helmet.Black -> R.string.av_c_black
            Helmet.Red -> R.string.av_c_red
            Helmet.Blue -> R.string.av_c_blue
            Helmet.Orange -> R.string.av_c_orange
            Helmet.Pink -> R.string.av_c_pink
        }
        is Lens -> when (c) {
            Lens.Clear -> R.string.av_lens_clear
            Lens.Amber -> R.string.av_lens_amber
            Lens.IceBlue -> R.string.av_c_ice_blue
            Lens.Green -> R.string.av_c_green
            Lens.Pink -> R.string.av_c_pink
            Lens.Silver -> R.string.av_c_silver
        }
        is Jacket -> when (c) {
            Jacket.Blue -> R.string.av_c_blue
            Jacket.Red -> R.string.av_c_red
            Jacket.Green -> R.string.av_c_green
            Jacket.Violet -> R.string.av_c_violet
            Jacket.Orange -> R.string.av_c_orange
            Jacket.Yellow -> R.string.av_c_yellow
            Jacket.White -> R.string.av_c_white
            Jacket.Black -> R.string.av_c_black
        }
        is Gloves -> when (c) {
            Gloves.Black -> R.string.av_c_black
            Gloves.White -> R.string.av_c_white
            Gloves.Red -> R.string.av_c_red
            Gloves.IceBlue -> R.string.av_c_ice_blue
            Gloves.Yellow -> R.string.av_c_yellow
            Gloves.Green -> R.string.av_c_green
        }
        is Pants -> when (c) {
            Pants.Black -> R.string.av_c_black
            Pants.Grey -> R.string.av_c_grey
            Pants.Navy -> R.string.av_c_navy
            Pants.Red -> R.string.av_c_red
            Pants.Olive -> R.string.av_c_olive
            Pants.White -> R.string.av_c_white
        }
        is Skis -> when (c) {
            Skis.Red -> R.string.av_c_red
            Skis.IceBlue -> R.string.av_c_ice_blue
            Skis.Yellow -> R.string.av_c_yellow
            Skis.Green -> R.string.av_c_green
            Skis.White -> R.string.av_c_white
            Skis.Violet -> R.string.av_c_violet
        }
        else -> error("no text for $c")
    }
}
