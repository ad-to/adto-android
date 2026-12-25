package app.adto

/** A signed-in customer, for [Adto.identify]. */
public class AdtoUser private constructor(builder: Builder) {
    public val customerId: String = builder.customerId
    public val name: String? = builder.name
    public val email: String? = builder.email
    public val phone: String? = builder.phone
    public val gender: AdtoGender? = builder.gender
    public val signInMethod: AdtoSignInMethod? = builder.signInMethod

    /** Leaves out who it is. */
    override fun toString(): String = "AdtoUser"

    /** @param customerId Your own id of the user. */
    public class Builder(internal val customerId: String) {
        internal var name: String? = null
            private set
        internal var email: String? = null
            private set
        internal var phone: String? = null
            private set
        internal var gender: AdtoGender? = null
            private set
        internal var signInMethod: AdtoSignInMethod? = null
            private set

        public fun name(value: String?): Builder = apply { name = value }

        public fun email(value: String?): Builder = apply { email = value }

        public fun phone(value: String?): Builder = apply { phone = value }

        public fun gender(value: AdtoGender?): Builder = apply { gender = value }

        /** How they signed up or signed in. Leave it out when the app does not know, as when it restores a session. */
        public fun signInMethod(value: AdtoSignInMethod?): Builder = apply { signInMethod = value }

        public fun build(): AdtoUser = AdtoUser(this)
    }
}

public enum class AdtoGender(internal val wireName: String) {
    FEMALE("f"),
    MALE("m"),
}

/** How a customer signed up or signed in. */
public enum class AdtoSignInMethod(internal val wireName: String) {
    /** Email and password. */
    EMAIL("email"),
    GOOGLE("google"),
    APPLE("apple"),
    FACEBOOK("facebook"),
    GITHUB("github"),

    /** A phone number. */
    PHONE("phone"),

    /** A guest or anonymous account. */
    GUEST("guest"),
    OTHER("other"),
}
