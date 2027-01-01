NDK ?= $(ANDROID_NDK_HOME)
CC := $(NDK)/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android31-clang
CFLAGS := -std=gnu11 -O2 -Wall -Wextra -Werror -ffreestanding -fPIE -fno-stack-protector \
          -fvisibility=hidden -fno-unwind-tables -mno-outline-atomics -fno-asynchronous-unwind-tables
LDFLAGS := -nostdlib -static -Wl,-pie,--no-dynamic-linker,-z,noexecstack,-z,max-page-size=16384,--no-undefined,-z,text
.DELETE_ON_ERROR:
OUTPUT ?= build/omdroid-native
$(OUTPUT): $(wildcard src/*) Makefile
	mkdir -p $(dir $@)
	$(CC) $(CFLAGS) src/*.S src/*.c $(LDFLAGS) -o $@
	! readelf -r $@ | grep -q R_AARCH64
	! readelf -l $@ | grep -q INTERP
