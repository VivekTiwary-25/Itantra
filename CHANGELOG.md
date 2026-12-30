# Changelog

What changed for the people who use iTantra, in a few plain lines per version. The newest version is on top.

## 1.5 (not released yet)

**New**
- Messages and their "delivered" notes get through a longer line of phones, also when nobody walks around. Every phone may hand a message on to three others.
- A short message goes through the air in one piece instead of three.
- A connection runs at a calmer pace while nothing is being sent on it, and is fast again the moment it is needed.
- Speech is ready sooner: the speech model of the last language is loaded quietly when the app opens, and right away when another language is chosen.
- A page "Advanced" at the bottom of "Experimental". "Load speech at start" is on, for phones with little memory it can be turned off. "High performance" is off: it keeps both speech models in memory and uses more cores.
- A phone with little free memory does not load speech early, and lets the model go while nobody speaks. In the background it goes after a minute. When there is no room even for a sentence, the app says so.
- "High power" is on at first now. Whoever moved the switch keeps their choice.

**Fixed**
- Phones in between let go of a message soon after it was delivered. Before, that could take an hour.
- Indian languages: when someone spoke and no text came, the recording is heard once more in two halves. Dictation says when it did not catch something, and goes on listening.
- What still arrives on a leftover connection is thrown away at once.
- A phone that could not become visible, or could not let others connect, tries again after 3, 6, 12 and then every 30 seconds.
- A search that has heard no phone for 2 minutes is started again.

## 1.4 (not released yet)

**New**
- English speech is understood by a bigger model, shrunk to fit. It gets fewer words wrong and more Indian names right, but needs more time for a sentence.
- The app takes less space: the big part of the English model is read inside the app and not unpacked a second time.
- The model for the nine Indian languages is shrunk too, from 670 to 400 MB, and understands as much as before.

**Fixed**
- Speech files that a newer version no longer needs are deleted.

## 1.3 (28 December 2026)

**New**
- A page "Experimental" with three switches. "Long range" and "High power" are off, "Name hints" is on.
  - Long range: uses Bluetooth's slower, longer-reaching mode when both phones have it and have it switched on. Otherwise everything stays normal.
  - High power: others may find this phone from further away.
  - Name hints: English speech listens for the names of your contacts and Indian cities. The names stay on the phone.
- The same page shows for every connected phone how it is connected, its signal, and how many messages were sent, arrived and are waiting. The full test log has the same facts.
- "Also block SOS": a switch for every blocked person. It is on, also for people who were blocked before.
- Every line in an SOS chat has a play button. Nothing is read aloud by itself.
- First responders get an alarm sound of its own. On a locked or dark phone the alarm fills the screen and flashes, at most twice a second. "Flash light for SOS" switches the light off.

**Fixed**
- Someone who sends another SOS is heard again after 5 minutes instead of an hour, also when they ask every few minutes.
- A phone that was switched off and on remembers which SOS made their sound already.
- An SOS that needs help again no longer stays silent on some phones.
- A quick answer to a connection check counts, so it is not asked twice.
- The full test log says whether a sound came from headphones or the loudspeaker.
- After a restart, someone you were helping and then blocked no longer sees you as coming, and their ended SOS does not come back.
- Someone blocked in two places is one entry, and one tap undoes it.
- An SOS you hid stays hidden when its phone connects again.
- A helper who had arrived and then left while out of reach is no longer shown as being there after their phone restarts.

**Still open**
- How far long range and high power really reach is not measured yet. That needs real phones.
- Your own SOS can still reach someone you blocked.
- An SOS goes only to phones in direct reach. It does not hop.

## 1.2 (27 December 2026)

**New**
- A page for every contact, and a page for sounds and alarms.
- Dictation goes on while another app is open, with a Stop button.
- "Keep me informed" brings back the notification that iTantra is on.
- Phone numbers, amounts and times that are spoken are written as digits.
- Swiping back, and setup progress on Home.

**Fixed**
- A connection on which one direction has died, for example after headphones connected, is noticed and made again.
- An SOS that was lost on such a connection is sent again at once.
- Loading a voice no longer holds up Bluetooth.

**Still open**
- After a restart a phone could make too many SOS sounds. Fixed in 1.3.

## 1.1 (26 December 2026)

**New**
- Adding each other by one scan, asking someone nearby, and blocking.
- Live talk, and dictation in the message box.
- Ten new voices, and new speech recognition for English and Indian languages. All of it comes inside the app.
- People whose messages may ring like an alarm.
- iTantra works in the background, with one switch to turn it off.
- A full test log that testers can send. It has no messages, names or keys in it.

**Fixed**
- An open SOS never vanishes, and the next SOS works.
- In a crowd, an SOS no longer waits behind messages.
- A sentence from a live talk that comes too late is shown with its time and not spoken.
