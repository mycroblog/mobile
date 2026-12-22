# The emoji of the pickers

`emoji.json` has every emoji of Unicode by group, with its skin tones (`t`, light to dark) and its name and keywords in
English and Japanese. Both apps bundle it. It is made from the data of Unicode and CLDR under the license in
[UnicodeLicense.txt](UnicodeLicense.txt), and never edited by hand:

```bash
task emoji:generate
```

The versions and digests of the sources are in `generate.mjs`. my accepts the emoji of the same version as reactions.
