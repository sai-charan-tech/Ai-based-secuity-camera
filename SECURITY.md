# Private data and issue reports

Contact details, raw media, private configuration and credentials do not belong in issue reports. Use synthetic records and remove identifying information from screenshots and logs. If you discover an exposed secret, revoke or rotate it at the provider. Removing a file from the latest commit leaves prior versions in history.

Keep local settings in the ignored `.env` file. Only the empty field template belongs in Git. Use a dedicated test database. Do not expose the development server to the internet. The public browser demo does not need any private services.

Report a concern privately to the maintainer through the contact links on [the GitHub profile](https://github.com/sai-charan-tech). Include the file path, affected revision and a redacted description.
