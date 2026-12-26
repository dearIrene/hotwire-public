# Hotwire Privacy Policy

Last changed 2026-12-27.

## The short version

Hotwire sends us nothing unless you say yes. If you say yes it tells us when it hits a problem so we can fix it, and
what it sends has nothing in it that says who you are.

## What this covers

This is about one thing, the "Send problems to the developers" setting in Hotwire. It's off by default. Hotwire asks
you once when you first set it up and you can change it in Settings whenever.

The store and update checks talk to Modrinth and that's between your game and Modrinth, the same as any launcher.
Pictures on a mod's page can come from other sites like Imgur or GitHub, and the ones Modrinth doesn't know go through
wsrv.nl like they do on Modrinth's own site.
This policy isn't about that.

Opening this policy in the game gets its newest text from GitHub, so you always read the current one.

## What gets sent when it's on

When Hotwire logs a warning or an error of its own it sends us a small note with:

- which warning it was, and the last 50 lines Hotwire itself logged before it. Only names from code (classes and
  methods), ids and file names of mods you have installed, version numbers, numbers, and common words from a fixed
  list (like "cannot", "because", "null") are kept. Every other word is replaced with "…" before anything leaves
  your PC, so a folder, an address or a name can't ride along
- if there was an error, its message, tidied the same way
- where in Hotwire's code it happened
- if there was an error, its type and the code locations it passed through
- how many times it happened that session, if it kept happening
- your Hotwire, Minecraft, mod loader and Java versions, your operating system's name and how much memory the game may use
- your mod list, as each mod's id and version
- what Hotwire did before the problem in that session, like "turned off X, took 2 seconds"
- a random number made fresh every time the game starts, so we can tell which notes came from the same game. It's
  new at every start and isn't tied to you, your PC or your install

If a game ends without closing right after Hotwire changed your mods (a hard crash), Hotwire sends the same kind of
note about that game the next time you start. It says whether that game left a crash report or a native crash file,
and for a native crash the file name of the library it crashed in (like a graphics driver's). It also includes the
first lines of the crash report, with player names, server addresses and folders removed. Neither file is sent whole.

If the game freezes while Hotwire is starting, the note also lists the slowest steps of Hotwire's start by Hotwire's
own names for them, with how long each took.

## What never gets sent

- your Minecraft name, account or UUID
- your IP address. Notes go through a small relay of ours first, which passes them on without your IP, so Sentry
  never sees it. The relay keeps nothing
- file paths, so nothing with your PC's user name in it
- server addresses
- chat
- your log file or whole crash reports
- an id for you or your install. There isn't one, only the per-start number above

Your mod list does come along and a mod list can be pretty unique, so two notes with the exact same list probably
came from the same game. That's the only thing that links them and it doesn't say who you are.

## Where it goes and how long we keep it

Notes pass through our relay on Cloudflare, which checks them and limits how many can come from one place, and are
stored with Sentry (Functional Software, Inc.) in their EU region in Frankfurt, Germany.
Sentry deletes them on its own after its retention period, which is 90 days at the time of writing.

Only the Hotwire developers can see them. We use them to find and fix bugs in Hotwire and for nothing else. We don't
sell them, share them or use them for ads.

## Saying no, or changing your mind

Say "No thanks" when Hotwire asks, or turn "Send problems to the developers" off in Settings. From then on nothing is
sent. Nothing about Hotwire works differently either way.

Since a note has nothing in it that says who sent it we can't look up "your" notes to delete them. They go away on
their own after the time above.

## Sending a full report yourself

Hotwire can also write a full report file when something goes wrong. That file stays on your PC. It only reaches us
if you send it to us yourself, and it has more in it than the notes above (your log with names, logins and addresses
taken out).

## Changes

If what Hotwire sends ever grows, Hotwire asks you again before sending the new thing. Changes to this page are in
its history on GitHub.

## Contact

Our Discord: https://discord.gg/NR5cSrvSDA
