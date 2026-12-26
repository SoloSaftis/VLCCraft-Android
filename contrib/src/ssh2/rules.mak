# ssh2

LIBSSH2_VERSION := 1.11.1
LIBSSH2_URL := https://www.libssh2.org/download/libssh2-$(LIBSSH2_VERSION).tar.xz

ifdef BUILD_NETWORK
PKGS += ssh2
endif
ifeq ($(call need_pkg,"libssh2"),)
PKGS_FOUND += ssh2
endif

$(TARBALLS)/libssh2-$(LIBSSH2_VERSION).tar.xz:
	$(call download_pkg,$(LIBSSH2_URL),ssh2)

.sum-ssh2: libssh2-$(LIBSSH2_VERSION).tar.xz

ssh2: libssh2-$(LIBSSH2_VERSION).tar.xz .sum-ssh2
	$(UNPACK)
	$(MOVE)

DEPS_ssh2 =
ifdef HAVE_ANDROID
# The libgcrypt backend lacks rsa-sha2, ECDSA, Ed25519 and Curve25519, so it
# has no host key type in common with a current OpenSSH server.
DEPS_ssh2 += openssl $(DEPS_openssl)
else ifndef HAVE_WIN32
DEPS_ssh2 += gcrypt $(DEPS_gcrypt)
else
ifdef HAVE_WINSTORE
# uses SecureZeroMemory
DEPS_ssh2 += alloweduwp $(DEPS_alloweduwp)
endif
endif

SSH2_CONF := -DBUILD_EXAMPLES=OFF -DLIBSSH2_BUILD_DOCS=OFF
ifdef HAVE_ANDROID
SSH2_CONF += -DCRYPTO_BACKEND:STRING=OpenSSL -DOPENSSL_ROOT_DIR=$(PREFIX) -DOPENSSL_USE_STATIC_LIBS=ON
else ifndef HAVE_WIN32
SSH2_CONF += -DCRYPTO_BACKEND:STRING=Libgcrypt
else
SSH2_CONF += -DCRYPTO_BACKEND:STRING=WinCNG
endif

.ssh2: ssh2 toolchain.cmake
	$(CMAKECLEAN)
	$(HOSTVARS_CMAKE) $(CMAKE) $(SSH2_CONF)
	+$(CMAKEBUILD)
	$(CMAKEINSTALL)
ifdef HAVE_ANDROID
	# libcrypto shares global names with GnuTLS, libdsm and libaribcaption, and
	# everything ends up in one library. Give libssh2 a renamed private copy.
	$(NM) -g --defined-only "$(PREFIX)/lib/libcrypto.a" 2>/dev/null | \
		awk 'NF == 3 { print $$3, "ssh2_priv_" $$3 }' | sort -u > $</crypto.syms
	test -s $</crypto.syms
	$(AR:%ar=%objcopy) --redefine-syms=$</crypto.syms "$(PREFIX)/lib/libssh2.a" $</ssh2-priv.a
	$(AR:%ar=%objcopy) --redefine-syms=$</crypto.syms "$(PREFIX)/lib/libcrypto.a" $</crypto-priv.a
	cd $< && rm -f all.a && printf 'create all.a\naddlib ssh2-priv.a\naddlib crypto-priv.a\nsave\nend\n' | $(AR) -M
	$(RANLIB) $</all.a
	cp $</all.a "$(PREFIX)/lib/libssh2.a"
	sed -i.orig -e '/^Requires/s/libcrypto//' -e 's/ -lcrypto//' "$(PREFIX)/lib/pkgconfig/libssh2.pc"
	rm -f "$(PREFIX)/lib/pkgconfig/libssh2.pc.orig"
endif
	touch $@
