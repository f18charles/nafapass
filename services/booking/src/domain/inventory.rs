pub fn available(capacity: i32, sold: i32) -> i32 {
    (capacity - sold).max(0)
}

pub fn can_sell(capacity: i32, sold: i32, quantity: i32) -> bool {
    quantity > 0 && i64::from(sold) + i64::from(quantity) <= i64::from(capacity)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn availability_never_goes_negative() {
        assert_eq!(available(10, 4), 6);
        assert_eq!(available(4, 10), 0);
    }

    #[test]
    fn sale_requires_capacity() {
        assert!(can_sell(10, 9, 1));
        assert!(!can_sell(10, 9, 2));
        assert!(!can_sell(10, 0, 0));
    }
}
