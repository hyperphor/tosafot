# Small bug
No way to delete blocks reporting LLM failure


# Small bug
Comemnts with <whatever> in them will interpret as a tag and not render it. 

# blyg-reply
ff posting a blyg to the PKG, and the source page is a blyg post, the tag should be #blyg-reply rather than #blyg

# Difficult issue
It's very different seeing a selection-and-response in context (with the sidebar and acutal tosafot)
And having the thing copied into Logseq. That requires more context

Could have a dumb rule like clip the paragraph.


# GMail
UI works on gmail messages but the annotations don't persist (? I think).
So, either
- fix
- turn it off on gmail pages (and other places where it doesn't work)

# Copy Markdown
- should include a link to the page (can always be deleted)
- should come out as single block tree, at least for the basic case of clip/query/response
  better for pasting into PKG, if it isn't automatic

# Don't pop up

Unless the selection is >3 characters long

# Would be nice
If Latex rendered properly eg
$$n^s = e^{s \ln n}$$


# IDEA
Customize AI source per-site
So, if reading VGR pages you got to vgr_zirp
Assumes there will be more and more of those around.
In fact, every site should have one, really,

OK, mad-visionary mode:
- every site has both an LLM oracle and an annotation db. 
(for "every" I mean, those that participate in this system)

Should set this up for AMMDI. A non-plugin version of Tosafot, plus the above mchinery.




# when exporting to current j page
Should be smart if its a brand-new day without a page yet 
Note: this featuer might just go away.

# UI
The popup needs a close box, or something stronger, the user needs a way to turn it off on a page (and turn it back on again).
Could minimize

# IDEA
let user choose a color for the annotation, that way if you want to make a new layer it is easy to distinguish (also using colors for different commenters, thats ok I guess)


# TODO
There's already a special display it puts up when it can't match an annotation to text – often happens if you annotate something on say a blog front page instead of the post. 

But you can't do anything about them! Or even see them. They should display and offer some options:
- delete
- move to a better page


# IDEA
For annotations on local html files – would be nice to be able to move them to different file or web page. 

Probably low priority

# TODO When you pick "Define" in the menu
Either do it immediately (probably better) or change the buttons at least to be just [Define], not [[Ask][Comment]] like now.

# IDEA Special case (for Github PRs, maybe others)

Like to annotate on a lengthy PR description – then those should be turned into actual PR comments 

# DONE Usability changes (0.8.0: auto-save, notes open on load unless closed, setting to turn off)
- when loading a page, always show the annotations unless they've been explicitly hidden. (Maybe make this an option)
- Save all annotations by default (which maybe means getting rid of the save button and associated machinery)


# recursion!
Need to be able to select text in a comment and operate on it.
Probably the result should just append to current sidebar box, need to experiment.

