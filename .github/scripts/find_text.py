"""Prints the centre of the first element whose text contains the argument (or equals it, with "exact"; or has that id, with "id")."""
import re
import sys

page = open("shots/ui.xml", encoding="utf-8").read()
how = sys.argv[2] if len(sys.argv) > 2 else ""
for text, name, a, b, c, d in re.findall(r'text="([^"]*)" resource-id="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', page):
    if name.endswith("/" + sys.argv[1]) if how == "id" else text == sys.argv[1] or (not how and sys.argv[1] in text):
        print((int(a) + int(c)) // 2, (int(b) + int(d)) // 2)
        break
