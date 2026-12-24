package com.example.livetv.ai

/** The questions and answers behind SLOTH's FAQ button. */
object SlothFaq {

    fun text(provider: String?, usageToday: String): String = """
HOW SLOTH WORKS

Find & Customize: choose Speak or Type, then ask for something to watch, ask about the guide or a program ("when is the news on?"), or ask for a change. The remote's mic button starts speaking right away.
Ask Me Anything: ask any general question, spoken or typed. The answer shows here; Up and Down scroll it.
New chat: forget the conversation and start over.

When you ask about TV, the app searches your own guide and shows results as cards. OK on a card lets you watch, record or set a reminder.

WHAT YOU CAN PERSONALIZE (just ask)

Themes: Black Red, Black Blue, Black Green, Black Orange, Midnight blue, Slate Purple, Light.
  "Switch to the midnight blue theme"
Any colors: describe them and SLOTH makes a theme.  "Make it look like the Lakers", "Dark forest green with gold highlights"
Accent color: red, blue, green, orange, purple, pink, teal, gold, or the theme's own.
  "Make the highlights gold"
Menus: how see-through they are.  "Make the menus solid"
Guide layout: channel numbers, channel names, one or two lines for names and titles, the color on the playing channel.
  "Show channel numbers in the guide"
Order: channels by name, number or playlist order; groups by name or playlist order.
Bottom menu: channel logo, progress bar, how long it stays up.
  "Keep the bottom menu up for 15 seconds"
Menu buttons: move, hide or show the buttons of the main menu and both bottom menus; bottom menu buttons can swap menus.
  "Move Favorite to the first bottom menu", "Make Favorite the first button on the second menu", "Put my buttons back"
EPG sources: SLOTH can find public guide files and add one to a playlist (you confirm). "Find a guide source for UK channels".
Groups: hide, show, rename or move them.  "Hide the shopping group", "Move the NFL group to the top"
Channels: rename, hide or bring back, add to favorites.  "Rename US: CNN to CNN", "Hide QVC", "Add ESPN to my favorites"
Order: move channels, or sort the guide.  "Put ESPN first in my favorites", "Sort the guide by channel number"
Name clean-up: "Clean up my favorite names, but keep NBA:". The app also suggests it when you change favorites.
Every other switch and choice in Settings: playback, live rewind, start on boot, recording and reminder times, guide updates.
  "Turn off live rewind", "Stop recordings 10 minutes late"
Recordings: schedule a channel by time, see what is scheduled, or cancel.
  "Record ESPN Saturday from 7 to 11 PM", "What is set to record?"

SLOTH always shows what it is about to change and waits for you to choose Apply. After that you can choose Undo. The same settings are also in Settings.

WHAT SLOTH CANNOT DO

It cannot touch playlists, logins, your PIN or parental locks, and it cannot delete finished recordings.
It cannot rewrite the app on the TV. To make your own version with new features, use the source code and its SETUP guide on a computer.

AI SERVICE AND PRIVACY

${if (provider == null) "No AI service is set up. Find & Customize does a simple keyword search; personalizing and Ask Me Anything need a service (Settings > AI assistant)."
    else "You are using $provider. Your questions, matching guide listings, channel and group names, scheduled recordings and the settings listed above can be sent to it. Your login and stream addresses are never sent."}
With a free Google Gemini key, Google may use what you send to improve its products.

CURRENT INFORMATION AND LIMITS

Ask Me Anything answers use a web search when your AI key includes it. If it does not, the answer comes from the AI's memory, says so underneath, and may be out of date. Google's free keys do not include web search for current Gemini models.
A TV question usually takes 2 requests; an Ask Me Anything question 1.

$usageToday
""".trim()
}
