# OpenSSL (libcrypto for libssh2 on Android)
# Apache-2.0: the combined binary has to be distributed under (L)GPLv3 terms.

OPENSSL_VERSION := 4.1.1
OPENSSL_URL := https://github.com/openssl/openssl/releases/download/openssl-$(OPENSSL_VERSION)/openssl-$(OPENSSL_VERSION).tar.gz

ifeq ($(call need_pkg,"libcrypto >= 3.0.0"),)
PKGS_FOUND += openssl
endif

ifeq ($(ARCH),aarch64)
OPENSSL_TARGET := linux-aarch64
else ifeq ($(ARCH),arm)
OPENSSL_TARGET := linux-armv4
else ifeq ($(ARCH),x86_64)
OPENSSL_TARGET := linux-x86_64-clang
else ifeq ($(ARCH),i386)
OPENSSL_TARGET := linux-x86-clang
endif

# Never read a configuration file: the build prefix does not exist on a device.
OPENSSL_CONF := --prefix=$(PREFIX) --libdir=lib --openssldir=/etc/ssl \
	no-shared no-module no-dso no-autoload-config no-apps no-docs no-tests \
	no-ui-console no-legacy
# Algorithms and protocols libssh2 has no use for. The first three need the
# legacy provider, and libssh2 would otherwise offer them.
OPENSSL_CONF += no-bf no-cast no-rc4 \
	no-aria no-camellia no-idea no-seed no-sm2 no-sm3 no-sm4 no-gost \
	no-whirlpool no-mdc2 no-blake2 no-scrypt no-argon2 no-siv no-ocb \
	no-ml-kem no-ml-dsa no-slh-dsa no-lms no-srp no-ec2m \
	no-cms no-cmp no-ct no-ocsp no-ts no-quic no-comp

$(TARBALLS)/openssl-$(OPENSSL_VERSION).tar.gz:
	$(call download_pkg,$(OPENSSL_URL),openssl)

.sum-openssl: openssl-$(OPENSSL_VERSION).tar.gz

openssl: openssl-$(OPENSSL_VERSION).tar.gz .sum-openssl
	$(UNPACK)
	$(MOVE)

.openssl: openssl
	$(if $(OPENSSL_TARGET),,$(error OpenSSL: no target set for $(ARCH)))
	cd $< && $(HOSTVARS_PIC) ./Configure $(OPENSSL_TARGET) $(OPENSSL_CONF)
	+$(MAKE) -C $< build_libs
	$(MAKE) -C $< install_dev
	touch $@
