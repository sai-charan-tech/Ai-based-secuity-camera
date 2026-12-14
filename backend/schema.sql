-- Empty schema for a private, disposable MySQL database.
CREATE TABLE IF NOT EXISTS owner_details (
    owner_id INT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(150) NOT NULL,
    phone VARCHAR(40) NOT NULL UNIQUE,
    email VARCHAR(254) NOT NULL,
    sample_status VARCHAR(3) NOT NULL DEFAULT 'No'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
