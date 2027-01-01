/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Source: https://github.com/roro2239/Stellar (MPL-2.0)
 * Modified for Saltfish Shell: package renamed to
 * com.sukisu.nova.stellaradb / com.sukisu.nova.adbplugin, Android/Compose
 * integration and Saltfish's UI/theme flow.
 */
package com.sukisu.nova.stellaradb

open class AdbException : Exception {

    constructor(cause: Throwable) : super(cause)
    constructor()
}

class AdbInvalidPairingCodeException : AdbException()

class AdbKeyException(cause: Throwable) : AdbException(cause)


class AdbShellV2UnsupportedExceptionForCompat : AdbException()
