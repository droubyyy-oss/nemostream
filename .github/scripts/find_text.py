"""Prints the centre of the first element whose text contains the argument."""
import re
import sys

page = open("shots/ui.xml", encoding="utf-8").read()
for text, a, b, c, d in re.findall(r'text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', page):
    if sys.argv[1] in text:
        print((int(a) + int(c)) // 2, (int(b) + int(d)) // 2)
        break
