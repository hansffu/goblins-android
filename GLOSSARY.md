# Goblins for Android

The phone is a **Client** in the [Goblins glossary](https://github.com/hansffu/goblins/blob/master/GLOSSARY.md). The terms below extend that vocabulary for the Android companion.

## Language

**Server entry**:
A saved connection on the phone to one **Server** on one **Host** under one account. A single **Host** can run several **Servers**.
_Avoid_: Host record, live connection

**Human’s queue**:
The **Human**’s collection of blocking conversations and pending **Host requests** across connected **Servers**. “Inbox” is the tab label, while a **Goblin**’s **Inbox** holds its **Messages** and **Notices**.
_Avoid_: Goblin Inbox, unread messages

**Needs-you count**:
The number of pending **Host requests** and blocking conversations awaiting a reply in the **Human’s queue**. Each conversation counts once regardless of how many questions it contains, and **Answered** conversations contribute zero.
_Avoid_: Unread count, number of waiting Goblins

**Answered**:
The state of a still-blocking conversation after the **Server** accepts the **Human**’s reply, including a counter-question, and before the **Goblin** writes again. The **Goblin** may still be waiting to read the reply.
_Avoid_: Read, resolved, unblocked

**Done**:
The record in the Inbox tab of the **Human**’s past answers and decisions on **Host requests**. An entry records the **Human**’s response even if the **Goblin** still has work to do.
_Avoid_: History, decision history

**Project**:
A repository on one **Server**, including all its **Worktrees**, or a **Working directory** outside a repository. Identical paths on different **Servers** belong to separate projects.
_Avoid_: Branch, Worktree

**Unconfirmed**:
The state of an action when the phone cannot tell whether the **Server** accepted it, such as sending a **Message**, deciding a **Host request**, or asking to **Run** a **Goblin**. The outcome can remain unknown after the phone reconnects.
_Avoid_: Failed, not sent, denied
