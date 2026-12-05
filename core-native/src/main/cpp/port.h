// SPDX-License-Identifier: GPL-2.0-only
#ifndef CLASSICMAC_PORT_H
#define CLASSICMAC_PORT_H

/* These entry points run at Mini vMac tick boundaries on the Android host. */
blnr ClassicMacInit(void);
void ClassicMacTick(void);
tMacErr ClassicMacEject(tDrive drive);
void ClassicMacSyncDisk(tDrive drive);

#endif
