[Overview](./00-overview.md)

# Identity and access

Who someone is and what they may do.

```mermaid
flowchart TD
R["Identity and access"]
R --> N0["Accounts: register"]
R --> N1["Accounts: sign in"]
R --> N2["Accounts: reset password"]
R --> N3["Guest verification"]
R --> N4["Roles and permissions"]
click N0 href "#accounts-register" "Open"
click N1 href "#accounts-sign-in" "Open"
click N2 href "#accounts-reset-password" "Open"
click N3 href "#guest-verification" "Open"
click N4 href "#roles-and-permissions" "Open"
```

- [Accounts: register](#accounts-register)
- [Accounts: sign in](#accounts-sign-in)
- [Accounts: reset password](#accounts-reset-password)
- [Guest verification](#guest-verification)
- [Roles and permissions](#roles-and-permissions)

## Accounts: register

```mermaid
flowchart TD
A([Register]) --> B[Enter details] --> C{Email already used?}
C -- yes --> D[Email a sign-in link, show same message]
C -- no --> E[Save user with hashed password] --> F[Email verification link] --> G{Opened in time?}
G -- no --> F2[Offer resend] --> F
G -- yes --> H([Verified])
```

[Back to Identity and access](#identity-and-access) | [Overview](./00-overview.md)

## Accounts: sign in

```mermaid
flowchart TD
A([Sign in]) --> B{Too many attempts?}
B -- yes --> C[Ask to wait]
B -- no --> D{Credentials correct?}
D -- no --> E[Count failure] --> A
D -- yes --> F{Email verified?}
F -- no --> G[Resend verification]
F -- yes --> H([Create session])
```

[Back to Identity and access](#identity-and-access) | [Overview](./00-overview.md)

## Accounts: reset password

```mermaid
flowchart TD
A([Forgot password]) --> B[Enter email] --> C[Same reply for any email] --> D[If account exists, send timed single-use link] --> E{Link valid?}
E -- no --> A
E -- yes --> F([Save password, end all sessions])
```

[Back to Identity and access](#identity-and-access) | [Overview](./00-overview.md)

## Guest verification

```mermaid
flowchart TD
A([Enter name, phone, ID]) --> B{Within request limit?}
B -- no --> C[Try later]
B -- yes --> D[Send one-time code] --> E{Correct and not expired?}
E -- yes --> F([Issue verified token])
E -- no --> G{Tries left?}
G -- yes --> E
G -- no --> D
```

[Back to Identity and access](#identity-and-access) | [Overview](./00-overview.md)

## Roles and permissions

```mermaid
flowchart TD
A([Protected request]) --> B{Signed in?}
B -- no --> C[Ask to sign in]
B -- yes --> D{Which action?}
D -- platform --> E{Is admin?}
D -- manage event --> F{Member of approved organisation?}
D -- check in --> G{In event_staff?}
D -- own order --> H{Is the buyer?}
E & F & G & H -- yes --> I([Allow])
E & F & G & H -- no --> J([Refuse])
```

[Back to Identity and access](#identity-and-access) | [Overview](./00-overview.md)
