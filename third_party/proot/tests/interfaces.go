// Go's net.Interfaces() and Interface.Addrs() read NETLINK_ROUTE dumps
// directly, also in static binaries, so ifshim's getifaddrs() doesn't
// help them (Selkie #14). Run natively, then under proot with
// PROOT_NETLINK=emulate; run.sh compares the outputs.
//
// SPDX-License-Identifier: GPL-2.0-or-later
package main

import (
	"fmt"
	"net"
	"os"
)

func main() {
	ifs, err := net.Interfaces()
	if err != nil {
		fmt.Println("interfaces:", err)
		os.Exit(1)
	}
	for _, i := range ifs {
		addrs, err := i.Addrs()
		if err != nil {
			fmt.Println("addrs:", err)
			os.Exit(1)
		}
		fmt.Println(i.Index, i.Name, i.MTU, i.Flags, i.HardwareAddr, addrs)
	}
}
