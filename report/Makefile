# make -C report          builds main.pdf
# make -C report clean    removes it
# Needs Tectonic (https://tectonic-typesetting.github.io, 0.17.0 was used). With TeX Live instead:
#   cd report && xelatex main.tex && xelatex main.tex
TECTONIC ?= tectonic

main.pdf: main.tex cpu/core.tex soc/soc.tex $(wildcard asm/*) $(wildcard soc/img/*)
	$(TECTONIC) main.tex

clean:
	rm -f main.pdf

.PHONY: clean
