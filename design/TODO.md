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

