.PHONY: check
check: frame-stats
	node check.js

frame-stats: main.rs total.o late.o
	rustc --edition=2021 -O -C linker=gcc $(RUSTFLAGS) -C link-arg=total.o -C link-arg=late.o $< -o $@

total.o: total.c
	gcc $(CFLAGS) -O2 -Wall -Werror -c $< -o $@

late.o: late.c
	clang $(CFLAGS) -O2 -Wall -Werror -c $< -o $@
