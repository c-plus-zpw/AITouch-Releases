CXXFLAGS ?= -std=c++17 -O2 -Wall -Wextra
CPPFLAGS ?= -I src
LDFLAGS  ?= -static -s

SRC = src/main.cpp src/json.cpp src/http.cpp src/guide.cpp
HDR = src/json.hpp src/http.hpp src/guide.hpp

HOST_ARCH := $(shell uname -m)
ifeq ($(HOST_ARCH),aarch64)
  CXX_ARM64 ?= g++
  CXX_X86_64 ?= x86_64-linux-gnu-g++
else ifeq ($(HOST_ARCH),x86_64)
  CXX_X86_64 ?= g++
  CXX_ARM64 ?= aarch64-linux-gnu-g++
else
  $(error 不支持的构建机架构: $(HOST_ARCH))
endif

.PHONY: all arm64 x86_64 test clean

all: build/aitouch-aarch64 build/aitouch-x86_64

arm64: build/aitouch-aarch64
x86_64: build/aitouch-x86_64

build/aitouch-aarch64: $(SRC) $(HDR)
	@mkdir -p build
	$(CXX_ARM64) $(CPPFLAGS) $(CXXFLAGS) $(SRC) $(LDFLAGS) -o $@

build/aitouch-x86_64: $(SRC) $(HDR)
	@mkdir -p build
	$(CXX_X86_64) $(CPPFLAGS) $(CXXFLAGS) $(SRC) $(LDFLAGS) -o $@

test: all
	AITOUCH_BIN=$(abspath build/aitouch-aarch64) python3 tests/test_aitouch.py

clean:
	rm -rf build
